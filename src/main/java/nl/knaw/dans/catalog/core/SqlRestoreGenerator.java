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
package nl.knaw.dans.catalog.core;

import nl.knaw.dans.convert.jpa.SwordTokenConverter;
import nl.knaw.dans.convert.jpa.UrnUuidConverter;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;

/**
 * Generates SQL scripts that restore deleted records of the catalog. The scripts are meant for PostgreSQL. They look up the dataset by its NBN rather
 * than by its database id, because a restored dataset gets a new id. Values of columns with a JPA converter are written as the converter stores them
 * in the database.
 */
public class SqlRestoreGenerator {
    private static final SwordTokenConverter swordTokenConverter = new SwordTokenConverter();
    private static final UrnUuidConverter urnUuidConverter = new UrnUuidConverter();

    /**
     * Generates a script that restores a deleted version export, with its file metas.
     *
     * @param dataset        the dataset of the version export
     * @param export         the deleted version export
     * @param includeDataset whether the dataset was deleted as well and must be restored first
     * @return the SQL script
     */
    public static String generateRestoreSql(Dataset dataset, DatasetVersionExport export, boolean includeDataset) {
        var sql = new StringBuilder();
        sql.append("BEGIN;\n\n");
        if (includeDataset) {
            appendDatasetInsert(sql, dataset);
        }
        appendVersionExportInsert(sql, dataset, export);
        sql.append("COMMIT;\n");
        return sql.toString();
    }

    /**
     * Generates a script that restores a deleted dataset, with all its version exports and their file metas.
     *
     * @param dataset the deleted dataset
     * @return the SQL script
     */
    public static String generateRestoreSql(Dataset dataset) {
        var sql = new StringBuilder();
        sql.append("BEGIN;\n\n");
        appendDatasetInsert(sql, dataset);
        dataset.getDatasetVersionExports().stream()
            .sorted(Comparator.comparing(DatasetVersionExport::getOcflObjectVersionNumber, Comparator.nullsFirst(Comparator.naturalOrder())))
            .forEach(export -> appendVersionExportInsert(sql, dataset, export));
        sql.append("COMMIT;\n");
        return sql.toString();
    }

    private static void appendDatasetInsert(StringBuilder sql, Dataset dataset) {
        sql.append("INSERT INTO dataset (nbn, dataverse_pid, sword_token, data_supplier, ocfl_storage_root) VALUES (\n");
        sql.append("  ").append(escape(dataset.getNbn())).append(",\n");
        sql.append("  ").append(escape(dataset.getDataversePid())).append(",\n");
        sql.append("  ").append(escape(swordTokenConverter.convertToDatabaseColumn(dataset.getSwordToken()))).append(",\n");
        sql.append("  ").append(escape(dataset.getDataSupplier())).append(",\n");
        sql.append("  ").append(escape(dataset.getOcflStorageRoot())).append("\n");
        sql.append(");\n\n");
    }

    private static void appendVersionExportInsert(StringBuilder sql, Dataset dataset, DatasetVersionExport export) {
        var hasFileMetas = export.getFileMetas() != null && !export.getFileMetas().isEmpty();
        var indent = hasFileMetas ? "  " : "";

        if (hasFileMetas) {
            sql.append("WITH new_export AS (\n");
        }
        sql.append(indent).append(
            "INSERT INTO dataset_version_export (dataset_id, bag_id, ocfl_object_version_number, created_timestamp, archived_timestamp, title, "
                + "dataverse_pid_version, other_id, other_id_version, metadata, deaccessioned, exporter, exporter_version, skeleton_record) VALUES (\n");
        sql.append(indent).append("  (SELECT id FROM dataset WHERE nbn = ").append(escape(dataset.getNbn())).append("),\n");
        sql.append(indent).append("  ")
            .append(export.getBagId() != null ? escape(urnUuidConverter.convertToDatabaseColumn(export.getBagId())) : "NULL").append(",\n");
        sql.append(indent).append("  ").append(format(export.getOcflObjectVersionNumber())).append(",\n");
        sql.append(indent).append("  ").append(format(export.getCreatedTimestamp())).append(",\n");
        sql.append(indent).append("  ").append(format(export.getArchivedTimestamp())).append(",\n");
        sql.append(indent).append("  ").append(escape(export.getTitle())).append(",\n");
        sql.append(indent).append("  ").append(escape(export.getDataversePidVersion())).append(",\n");
        sql.append(indent).append("  ").append(escape(export.getOtherId())).append(",\n");
        sql.append(indent).append("  ").append(escape(export.getOtherIdVersion())).append(",\n");
        if (export.getMetadata() == null) {
            sql.append(indent).append("  NULL,\n");
        }
        else {
            sql.append(indent).append("  lo_from_bytea(0, convert_to(").append(escape(export.getMetadata())).append(", 'UTF8')),\n");
        }
        sql.append(indent).append("  ").append(format(export.getDeaccessioned())).append(",\n");
        sql.append(indent).append("  ").append(escape(export.getExporter())).append(",\n");
        sql.append(indent).append("  ").append(escape(export.getExporterVersion())).append(",\n");
        sql.append(indent).append("  ").append(format(export.getSkeletonRecord())).append("\n");

        if (!hasFileMetas) {
            sql.append(");\n\n");
            return;
        }

        sql.append("  ) RETURNING id\n");
        sql.append(")\n");
        sql.append("INSERT INTO file_meta (version_export_id, filepath, file_uri, byte_size, sha1sum) VALUES\n");
        var fileMetas = export.getFileMetas();
        for (int i = 0; i < fileMetas.size(); i++) {
            var fileMeta = fileMetas.get(i);
            sql.append("  ((SELECT id FROM new_export), ");
            sql.append(escape(fileMeta.getFilepath())).append(", ");
            sql.append(fileMeta.getFileUri() != null ? escape(fileMeta.getFileUri().toString()) : "NULL").append(", ");
            sql.append(format(fileMeta.getByteSize())).append(", ");
            sql.append(escape(fileMeta.getSha1sum())).append(")");
            sql.append(i < fileMetas.size() - 1 ? ",\n" : ";\n\n");
        }
    }

    private static String escape(String value) {
        if (value == null) {
            return "NULL";
        }
        return "'" + value.replace("'", "''") + "'";
    }

    private static String format(Boolean value) {
        if (value == null) {
            return "NULL";
        }
        return value ? "TRUE" : "FALSE";
    }

    private static String format(Number value) {
        if (value == null) {
            return "NULL";
        }
        return value.toString();
    }

    private static String format(OffsetDateTime value) {
        if (value == null) {
            return "NULL";
        }
        return escape(value.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
    }
}
