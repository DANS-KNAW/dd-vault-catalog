/*
 * Copyright (C) 2022 DANS - Data Archiving and Networked Services (info@dans.knaw.nl)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nl.knaw.dans.catalog.resources;

import io.dropwizard.hibernate.UnitOfWork;
import io.dropwizard.views.common.View;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import nl.knaw.dans.catalog.Conversions;
import nl.knaw.dans.catalog.api.DatasetDto;
import nl.knaw.dans.catalog.api.VersionExportDto;
import nl.knaw.dans.catalog.core.Dataset;
import nl.knaw.dans.catalog.core.DatasetVersionExport;
import nl.knaw.dans.catalog.core.SqlRestoreGenerator;
import nl.knaw.dans.catalog.db.DatasetDao;
import org.apache.hc.core5.http.HeaderElement;
import org.apache.hc.core5.http.message.BasicHeaderValueParser;
import org.apache.hc.core5.http.message.ParserCursor;
import org.mapstruct.factory.Mappers;

import javax.ws.rs.NotFoundException;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.Response.Status;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@RequiredArgsConstructor
@Slf4j
public class DatasetApiResource implements DatasetApi {
    private static final Conversions conversions = Mappers.getMapper(Conversions.class);

    @NonNull
    private final DatasetDao datasetDao;

    @NonNull
    private final Path restoreScriptsDirectory;

    private final boolean deletionEnabled;

    @Override
    @UnitOfWork
    public Response addDataset(String nbn, DatasetDto datasetDto) {
        if (!nbn.equals(datasetDto.getNbn())) {
            return Response.status(Response.Status.BAD_REQUEST).entity("NBN in path and body do not match").build();
        }
        var dataset = datasetDao.findByNbn(nbn);
        if (dataset.isPresent()) {
            return Response.status(Response.Status.CONFLICT).entity("Dataset already exists").build();
        }
        datasetDao.save(conversions.convert(datasetDto));
        return Response.ok().build();
    }

    @Override
    @UnitOfWork
    public Response updateVersionExport(String nbn, Integer ocflObjectVersion, VersionExportDto versionExportDto) {
        var datasetOptional = datasetDao.findByNbn(nbn);
        if (datasetOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("Dataset not found").build();
        }
        var dataset = datasetOptional.get();
        var datasetVersionExportOptional = dataset.getDatasetVersionExports().stream()
            .filter(dve -> dve.getOcflObjectVersionNumber().equals(versionExportDto.getOcflObjectVersionNumber()))
            .findFirst();
        if (datasetVersionExportOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("DatasetVersionExport not found").build();
        }
        var datasetVersionExport = datasetVersionExportOptional.get();
        if (!datasetVersionExport.getSkeletonRecord()) {
            return Response.status(Response.Status.CONFLICT).entity("Not a skeleton record. Cannot update").build();
        }
        conversions.updateVersionExportFromDto(versionExportDto, datasetVersionExport);
        datasetDao.save(dataset);
        return Response.ok().build();
    }

    @Override
    @UnitOfWork
    public Response addVersionExport(String nbn, VersionExportDto versionExportDto) {
        var datasetOptional = datasetDao.findByNbn(nbn);
        if (datasetOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("Dataset not found").build();
        }
        var dataset = datasetOptional.get();
        var latestDatasetVersionExportOptional = dataset.getDatasetVersionExports().stream()
            .max(Comparator.comparing(DatasetVersionExport::getOcflObjectVersionNumber));

        if (latestDatasetVersionExportOptional.isPresent()
            && latestDatasetVersionExportOptional.get().getOcflObjectVersionNumber() + 1 != versionExportDto.getOcflObjectVersionNumber()) {
            return Response.status(Status.CONFLICT).entity("ocflVersionNumber must be one higher than latest existing version's").build();
        }
        var versionExport = conversions.convert(versionExportDto);
        versionExport.setDataset(dataset);
        dataset.getDatasetVersionExports().add(versionExport);
        datasetDao.save(dataset);
        return Response.ok().build();
    }

    @Override
    @UnitOfWork
    public Response setVersionExportArchivedTimestamp(String nbn, Integer ocflObjectVersionNumber, OffsetDateTime archivedTimestamp) {
        var datasetOptional = datasetDao.findByNbn(nbn);
        if (datasetOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("Dataset not found").build();
        }
        var dataset = datasetOptional.get();
        var datasetVersionExportOptional = dataset.getDatasetVersionExports().stream()
            .filter(dve -> dve.getOcflObjectVersionNumber().equals(ocflObjectVersionNumber))
            .findFirst();
        if (datasetVersionExportOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("DatasetVersionExport not found").build();
        }
        var datasetVersionExport = datasetVersionExportOptional.get();
        if (datasetVersionExport.getArchivedTimestamp() != null) {
            return Response.status(Response.Status.CONFLICT).entity("Archived timestamp is already set").build();
        }
        datasetVersionExport.setArchivedTimestamp(archivedTimestamp);
        datasetDao.save(dataset);
        return Response.ok().build();
    }

    @Override
    @UnitOfWork
    public Response getDataset(String nbn, String accept) {
        var parser = new BasicHeaderValueParser();
        var acceptedMediaTypes = Arrays.stream(parser.parseElements(accept, new ParserCursor(0, accept.length())))
            .map(HeaderElement::getName)
            .map(MediaType::valueOf);
        Optional<Dataset> datasetOptional = datasetDao.findByNbn(nbn);
        if (datasetOptional.isEmpty()) {
            // Make sure you do not try to return a view when the client does not accept HTML, because this will cause Jackson to try to serialize the view, which is not a JavaBean.
            if (acceptedMediaTypes.anyMatch(MediaType.TEXT_HTML_TYPE::isCompatible)) {
                return Response.status(Response.Status.NOT_FOUND).entity(new FindDatasetView()).build();
            }
            else {
                return Response.status(Response.Status.NOT_FOUND).build();
            }
        }
        Dataset dataset = datasetOptional.get();
        if (acceptedMediaTypes.anyMatch(MediaType.TEXT_HTML_TYPE::isCompatible)) {
            View view = new DatasetView(dataset);
            return Response.ok(view).build();
        }
        else {
            return Response.ok(conversions.convert(dataset)).build();
        }
    }

    @Override
    @UnitOfWork
    public Response getDatasetBySwordToken(String swordToken) {
        var dataset = datasetDao.findBySwordToken(swordToken).orElseThrow(() -> new NotFoundException("Dataset not found"));
        return Response.ok(conversions.convert(dataset)).build();
    }

    @Override
    @UnitOfWork
    public Response getVersionExport(String nbn, Integer ocflObjectVersionNumber) {
        var dataset = datasetDao.findByNbn(nbn).orElseThrow(() -> new NotFoundException("Dataset not found"));
        var datasetVersionExport = dataset.getDatasetVersionExports().stream()
            .filter(dve -> dve.getOcflObjectVersionNumber().equals(ocflObjectVersionNumber))
            .findFirst()
            .orElseThrow(() -> new NotFoundException("DatasetVersionExport not found"));
        return Response.ok(conversions.convert(datasetVersionExport)).build();
    }

    @Override
    @UnitOfWork
    public Response deleteDataset(String nbn) {
        if (!deletionEnabled) {
            return deletionDisabledResponse();
        }
        var datasetOptional = datasetDao.findByNbn(nbn);
        if (datasetOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("Dataset not found").build();
        }
        var dataset = datasetOptional.get();
        Path restoreScript;
        try {
            restoreScript = writeRestoreScript(SqlRestoreGenerator.generateRestoreSql(dataset),
                String.format("restore_%s_%s.sql", safeFileNamePart(nbn), timestamp()));
        }
        catch (IOException e) {
            log.error("Failed to write restore script for dataset {}", nbn, e);
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR).entity("Failed to write restore script").build();
        }
        var largeObjectsDeleted = datasetDao.deleteMetadataLargeObjects(dataset.getDatasetVersionExports());
        datasetDao.delete(dataset);
        log.info("Deleted dataset {} with {} version export(s) and {} metadata large object(s); restore script: {}", nbn,
            dataset.getDatasetVersionExports().size(), largeObjectsDeleted, restoreScript);
        return Response.noContent().build();
    }

    @Override
    @UnitOfWork
    public Response deleteVersionExport(String nbn, Integer ocflObjectVersion, Boolean force) {
        if (!deletionEnabled) {
            return deletionDisabledResponse();
        }
        var datasetOptional = datasetDao.findByNbn(nbn);
        if (datasetOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("Dataset not found").build();
        }
        var dataset = datasetOptional.get();
        var datasetVersionExportOptional = dataset.getDatasetVersionExports().stream()
            .filter(dve -> dve.getOcflObjectVersionNumber().equals(ocflObjectVersion))
            .findFirst();
        if (datasetVersionExportOptional.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).entity("DatasetVersionExport not found").build();
        }

        var latestVersion = dataset.getDatasetVersionExports().stream()
            .map(DatasetVersionExport::getOcflObjectVersionNumber)
            .max(Integer::compareTo)
            .orElse(0);

        if (!ocflObjectVersion.equals(latestVersion) && !Boolean.TRUE.equals(force)) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Cannot delete non-latest version export without force").build();
        }

        var datasetVersionExport = datasetVersionExportOptional.get();
        var deleteDataset = dataset.getDatasetVersionExports().size() == 1;
        var sql = SqlRestoreGenerator.generateRestoreSql(dataset, datasetVersionExport, deleteDataset);
        Path restoreScript;
        try {
            restoreScript = writeRestoreScript(sql, String.format("restore_%s_%d_%s.sql", safeFileNamePart(nbn), ocflObjectVersion, timestamp()));
        }
        catch (IOException e) {
            log.error("Failed to write restore script for version export {} {}", nbn, ocflObjectVersion, e);
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR).entity("Failed to write restore script").build();
        }

        var largeObjectsDeleted = datasetDao.deleteMetadataLargeObjects(List.of(datasetVersionExport));
        if (deleteDataset) {
            datasetDao.delete(dataset);
        }
        else {
            dataset.getDatasetVersionExports().remove(datasetVersionExport);
            datasetDao.save(dataset);
        }
        log.info("Deleted version export {} {}{} and {} metadata large object(s); restore script: {}", nbn, ocflObjectVersion,
            deleteDataset ? " and its dataset" : "", largeObjectsDeleted, restoreScript);
        return Response.noContent().build();
    }

    private Response deletionDisabledResponse() {
        return Response.status(Response.Status.FORBIDDEN).entity("Deletion is disabled in the configuration of the service").build();
    }

    private Path writeRestoreScript(String sql, String fileName) throws IOException {
        Files.createDirectories(restoreScriptsDirectory);
        var directory = restoreScriptsDirectory.normalize();
        var target = directory.resolve(fileName).normalize();
        // The file name is derived from the NBN in the request; make sure it cannot point outside the restore scripts directory
        if (!target.startsWith(directory) || !directory.equals(target.getParent())) {
            throw new IllegalArgumentException("Invalid restore script file name: " + fileName);
        }
        Files.writeString(target, sql, StandardOpenOption.CREATE_NEW);
        return target;
    }

    private static String safeFileNamePart(String value) {
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String timestamp() {
        return DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS").format(LocalDateTime.now());
    }
}
