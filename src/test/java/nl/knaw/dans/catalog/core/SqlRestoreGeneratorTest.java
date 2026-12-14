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

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class SqlRestoreGeneratorTest {

    @Test
    void generateRestoreSql_should_include_dataset_insert_if_requested() throws Exception {
        var dataset = new Dataset();
        dataset.setId(1L);
        dataset.setNbn("urn:nbn:nl:ui:13-1234");
        dataset.setDataversePid("doi:10.1234/5678");
        dataset.setSwordToken("sword:00000000-0000-0000-0000-000000000123");
        dataset.setDataSupplier("DataSupplier");
        dataset.setOcflStorageRoot("/path/to/root");

        var export = new DatasetVersionExport();
        export.setId(10L);
        export.setDataset(dataset);
        export.setBagId(new URI("urn:uuid:12345678-1234-1234-1234-123456789012"));
        export.setOcflObjectVersionNumber(1);
        export.setCreatedTimestamp(OffsetDateTime.of(2023, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC));
        export.setArchivedTimestamp(OffsetDateTime.of(2023, 1, 2, 12, 0, 0, 0, ZoneOffset.UTC));
        export.setTitle("My Title");
        export.setDataversePidVersion("1.0");
        export.setOtherId("other-1");
        export.setOtherIdVersion("1.1");
        export.setMetadata("some metadata");
        export.setDeaccessioned(false);
        export.setExporter("Exporter");
        export.setExporterVersion("1.0");
        export.setSkeletonRecord(false);

        var fileMeta = new FileMeta();
        fileMeta.setId(100L);
        fileMeta.setVersionExport(export);
        fileMeta.setFilepath("data/file.txt");
        fileMeta.setFileUri(new URI("http://example.com/file.txt"));
        fileMeta.setByteSize(1024L);
        fileMeta.setSha1sum("abcdef123456");

        export.addFileMeta(fileMeta);

        String sql = SqlRestoreGenerator.generateRestoreSql(dataset, export, true);

        assertThat(sql).contains("BEGIN;");
        assertThat(sql).contains("INSERT INTO dataset (nbn, dataverse_pid, sword_token, data_supplier, ocfl_storage_root) VALUES (");
        assertThat(sql).contains("'urn:nbn:nl:ui:13-1234',");
        assertThat(sql).contains("'doi:10.1234/5678',");
        // Stored without prefixes, as the JPA converters do
        assertThat(sql).contains("'00000000-0000-0000-0000-000000000123',");
        assertThat(sql).contains("'DataSupplier',");
        assertThat(sql).contains("'/path/to/root'");
        assertThat(sql).contains("WITH new_export AS (");
        assertThat(sql).contains(") RETURNING id");
        assertThat(sql).contains("INSERT INTO dataset_version_export");
        assertThat(sql).contains("(SELECT id FROM dataset WHERE nbn = 'urn:nbn:nl:ui:13-1234'),");
        assertThat(sql).contains("'12345678-1234-1234-1234-123456789012',");
        assertThat(sql).doesNotContain("urn:uuid:");
        assertThat(sql).doesNotContain("sword:");
        assertThat(sql).contains("1,");
        assertThat(sql).contains("'2023-01-01T12:00:00Z',");
        assertThat(sql).contains("'2023-01-02T12:00:00Z',");
        assertThat(sql).contains("'My Title',");
        assertThat(sql).contains("FALSE,");
        assertThat(sql).contains("'Exporter',");

        assertThat(sql).contains("INSERT INTO file_meta");
        assertThat(sql).contains("((SELECT id FROM new_export),");
        assertThat(sql).contains("'data/file.txt',");
        assertThat(sql).contains("'http://example.com/file.txt',");
        assertThat(sql).contains("1024,");
        assertThat(sql).contains("'abcdef123456'");

        assertThat(sql).contains("COMMIT;");
    }

    @Test
    void generateRestoreSql_should_not_include_dataset_insert_if_not_requested() {
        var dataset = new Dataset();
        dataset.setId(1L);

        var export = new DatasetVersionExport();
        export.setId(10L);
        export.setDataset(dataset);
        export.setOcflObjectVersionNumber(1);

        String sql = SqlRestoreGenerator.generateRestoreSql(dataset, export, false);

        assertThat(sql).doesNotContain("INSERT INTO dataset (");
        assertThat(sql).contains("INSERT INTO dataset_version_export");
    }

    @Test
    void generateRestoreSql_should_escape_single_quotes() {
        var dataset = new Dataset();
        dataset.setId(1L);
        dataset.setNbn("urn:nbn:nl:ui:13-1234");
        dataset.setDataversePid("doi:10.1234/5678");
        dataset.setOcflStorageRoot("/path/to/root");

        var export = new DatasetVersionExport();
        export.setId(10L);
        export.setDataset(dataset);
        export.setOcflObjectVersionNumber(1);
        export.setTitle("Title with 'single quotes'");

        String sql = SqlRestoreGenerator.generateRestoreSql(dataset, export, false);

        assertThat(sql).contains("'Title with ''single quotes'''");
    }

    @Test
    void generateRestoreSql_should_handle_null_values() {
        var dataset = new Dataset();
        dataset.setId(1L);

        var export = new DatasetVersionExport();
        export.setId(10L);
        export.setDataset(dataset);
        export.setOcflObjectVersionNumber(1);
        // leaving many fields null, including boolean, string, numbers, dates

        String sql = SqlRestoreGenerator.generateRestoreSql(dataset, export, true);

        // check that "NULL" without quotes is printed for null values instead of "null" string
        assertThat(sql).contains("INSERT INTO dataset (nbn, dataverse_pid, sword_token, data_supplier, ocfl_storage_root) VALUES (\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL\n" +
            ");\n");
        assertThat(sql).contains("  (SELECT id FROM dataset WHERE nbn = NULL),\n" +
            "  NULL,\n" +
            "  1,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL,\n" +
            "  NULL\n" +
            ");\n");
    }

    @Test
    void generateRestoreSql_for_dataset_should_restore_dataset_and_all_version_exports_in_version_order() throws Exception {
        var dataset = new Dataset();
        dataset.setId(1L);
        dataset.setNbn("urn:nbn:nl:ui:13-1234");
        dataset.setOcflStorageRoot("/path/to/root");
        dataset.addDatasetVersionExport(versionExport(2, "urn:uuid:22222222-2222-2222-2222-222222222222"));
        var v1 = versionExport(1, "urn:uuid:11111111-1111-1111-1111-111111111111");
        var fileMeta = new FileMeta();
        fileMeta.setFilepath("data/file.txt");
        fileMeta.setFileUri(new URI("http://example.com/file.txt"));
        fileMeta.setByteSize(1024L);
        fileMeta.setSha1sum("abcdef123456");
        v1.addFileMeta(fileMeta);
        dataset.addDatasetVersionExport(v1);

        String sql = SqlRestoreGenerator.generateRestoreSql(dataset);

        assertThat(sql).startsWith("BEGIN;\n\nINSERT INTO dataset (nbn, dataverse_pid, sword_token, data_supplier, ocfl_storage_root) VALUES (\n");
        assertThat(sql).endsWith("COMMIT;\n");
        assertThat(sql).containsSubsequence(
            "INSERT INTO dataset (",
            "'11111111-1111-1111-1111-111111111111'",
            "INSERT INTO file_meta (version_export_id, filepath, file_uri, byte_size, sha1sum) VALUES\n" +
                "  ((SELECT id FROM new_export), 'data/file.txt', 'http://example.com/file.txt', 1024, 'abcdef123456');\n",
            "'22222222-2222-2222-2222-222222222222'");
        assertThat(sql.split("INSERT INTO dataset_version_export", -1)).hasSize(3);
        assertThat(sql.split("\\(SELECT id FROM dataset WHERE nbn = 'urn:nbn:nl:ui:13-1234'\\)", -1)).hasSize(3);
    }

    @Test
    void generateRestoreSql_for_dataset_without_version_exports_should_only_restore_dataset() {
        var dataset = new Dataset();
        dataset.setNbn("urn:nbn:nl:ui:13-1234");
        dataset.setOcflStorageRoot("/path/to/root");

        String sql = SqlRestoreGenerator.generateRestoreSql(dataset);

        assertThat(sql).contains("INSERT INTO dataset (");
        assertThat(sql).doesNotContain("INSERT INTO dataset_version_export");
    }

    private static DatasetVersionExport versionExport(int ocflObjectVersionNumber, String bagId) throws Exception {
        var export = new DatasetVersionExport();
        export.setBagId(new URI(bagId));
        export.setOcflObjectVersionNumber(ocflObjectVersionNumber);
        export.setCreatedTimestamp(OffsetDateTime.of(2023, 1, ocflObjectVersionNumber, 12, 0, 0, 0, ZoneOffset.UTC));
        export.setSkeletonRecord(false);
        return export;
    }
}
