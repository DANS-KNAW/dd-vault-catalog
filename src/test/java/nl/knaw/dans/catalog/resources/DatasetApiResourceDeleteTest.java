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

import io.dropwizard.testing.junit5.DropwizardExtensionsSupport;
import io.dropwizard.testing.junit5.ResourceExtension;
import nl.knaw.dans.catalog.core.Dataset;
import nl.knaw.dans.catalog.core.DatasetVersionExport;
import nl.knaw.dans.catalog.db.DatasetDao;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(DropwizardExtensionsSupport.class)
public class DatasetApiResourceDeleteTest {
    private static final Path testDir = Path.of("target/test/DatasetApiResourceDeleteTest");
    private static final Path restoreScriptsDir = testDir.resolve("restore-scripts");
    private static final String NBN = "urn:nbn:nl:ui:13-1234-5678";
    private static final DatasetDao datasetDao = mock(DatasetDao.class);

    private final ResourceExtension enabled = ResourceExtension.builder()
        .addResource(new DatasetApiResource(datasetDao, restoreScriptsDir, true))
        .build();

    private final ResourceExtension disabled = ResourceExtension.builder()
        .addResource(new DatasetApiResource(datasetDao, restoreScriptsDir, false))
        .build();

    @BeforeEach
    public void setUp() throws Exception {
        FileUtils.deleteDirectory(testDir.toFile());
    }

    @AfterEach
    public void tearDown() {
        Mockito.reset(datasetDao);
    }

    @Test
    public void deleteDataset_should_return_403_and_delete_nothing_if_deletion_is_disabled() {
        when(datasetDao.findByNbn(NBN)).thenReturn(Optional.of(dataset(1, 2)));

        var response = disabled.target("/dataset/" + NBN).request().delete();

        assertThat(response.getStatus()).isEqualTo(403);
        verify(datasetDao, never()).delete(any());
        verify(datasetDao, never()).deleteMetadataLargeObjects(any());
        assertThat(restoreScriptsDir).doesNotExist();
    }

    @Test
    public void deleteDataset_should_return_404_if_dataset_does_not_exist() {
        when(datasetDao.findByNbn(NBN)).thenReturn(Optional.empty());

        var response = enabled.target("/dataset/" + NBN).request().delete();

        assertThat(response.getStatus()).isEqualTo(404);
        verify(datasetDao, never()).delete(any());
        verify(datasetDao, never()).deleteMetadataLargeObjects(any());
    }

    @Test
    public void deleteDataset_should_write_restore_script_and_delete_dataset() throws Exception {
        var dataset = dataset(1, 2);
        when(datasetDao.findByNbn(NBN)).thenReturn(Optional.of(dataset));

        var response = enabled.target("/dataset/" + NBN).request().delete();

        assertThat(response.getStatus()).isEqualTo(204);
        var restoreScript = singleRestoreScript();
        assertThat(restoreScript.getFileName().toString()).startsWith("restore_urn_nbn_nl_ui_13-1234-5678_").endsWith(".sql");
        var sql = Files.readString(restoreScript);
        assertThat(sql).contains("INSERT INTO dataset (");
        assertThat(sql.split("INSERT INTO dataset_version_export", -1)).hasSize(3);
        verify(datasetDao).deleteMetadataLargeObjects(dataset.getDatasetVersionExports());
        verify(datasetDao).delete(dataset);
    }

    @Test
    public void deleteDataset_should_return_500_and_delete_nothing_if_restore_script_cannot_be_written() throws Exception {
        Files.createDirectories(testDir);
        Files.writeString(restoreScriptsDir, "not a directory");
        when(datasetDao.findByNbn(NBN)).thenReturn(Optional.of(dataset(1)));

        var response = enabled.target("/dataset/" + NBN).request().delete();

        assertThat(response.getStatus()).isEqualTo(500);
        verify(datasetDao, never()).delete(any());
        verify(datasetDao, never()).deleteMetadataLargeObjects(any());
    }

    @Test
    public void deleteVersionExport_should_return_403_and_delete_nothing_if_deletion_is_disabled() {
        var dataset = dataset(1, 2);
        when(datasetDao.findByNbn(NBN)).thenReturn(Optional.of(dataset));

        var response = disabled.target("/dataset/" + NBN + "/versionExport/2").request().delete();

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(dataset.getDatasetVersionExports()).hasSize(2);
        verify(datasetDao, never()).save(any());
        verify(datasetDao, never()).delete(any());
        verify(datasetDao, never()).deleteMetadataLargeObjects(any());
        assertThat(restoreScriptsDir).doesNotExist();
    }

    @Test
    public void deleteVersionExport_should_write_restore_script_and_delete_version_export() throws Exception {
        var dataset = dataset(1, 2);
        when(datasetDao.findByNbn(NBN)).thenReturn(Optional.of(dataset));

        var response = enabled.target("/dataset/" + NBN + "/versionExport/2").request().delete();

        assertThat(response.getStatus()).isEqualTo(204);
        var restoreScript = singleRestoreScript();
        assertThat(restoreScript.getFileName().toString()).startsWith("restore_urn_nbn_nl_ui_13-1234-5678_2_").endsWith(".sql");
        var sql = Files.readString(restoreScript);
        assertThat(sql).doesNotContain("INSERT INTO dataset (");
        assertThat(sql).contains("INSERT INTO dataset_version_export");
        assertThat(dataset.getDatasetVersionExports()).extracting(DatasetVersionExport::getOcflObjectVersionNumber).containsExactly(1);
        verify(datasetDao).deleteMetadataLargeObjects(
            argThat(exports -> exports.size() == 1 && exports.iterator().next().getOcflObjectVersionNumber() == 2));
        verify(datasetDao).save(dataset);
    }

    private static Path singleRestoreScript() throws Exception {
        try (var files = Files.list(restoreScriptsDir)) {
            var scripts = files.toList();
            assertThat(scripts).hasSize(1);
            return scripts.get(0);
        }
    }

    private static Dataset dataset(int... ocflObjectVersionNumbers) {
        var dataset = new Dataset();
        dataset.setId(1L);
        dataset.setNbn(NBN);
        dataset.setOcflStorageRoot("root");
        for (var number : ocflObjectVersionNumbers) {
            var export = new DatasetVersionExport();
            export.setOcflObjectVersionNumber(number);
            export.setBagId(URI.create("urn:uuid:00000000-0000-0000-0000-00000000000" + number));
            export.setCreatedTimestamp(OffsetDateTime.now());
            dataset.addDatasetVersionExport(export);
        }
        return dataset;
    }
}
