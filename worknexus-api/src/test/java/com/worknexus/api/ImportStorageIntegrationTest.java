package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.worknexus.api.files.FileController;
import com.worknexus.api.imports.ImportController;
import com.worknexus.common.TraceContext;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class ImportStorageIntegrationTest {

    private static final long WORKSPACE_ID = 100L;
    private static final long OPERATOR_ID = 101L;
    private static final byte[] PNG_BYTES = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        'W', '7', '-', '2', '-', 'p', 'n', 'g'
    };
    private static final String TEXT_CONTENT = "{\"title\":\"Demo Report\",\"amount\":100}";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private FileController fileController;

    @Autowired
    private ImportController importController;

    @BeforeEach
    void prepareFixture() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM notification");
        jdbcTemplate.update(
                "INSERT IGNORE INTO workspace (id, type, owner_id, dept_id, name, quota_bytes) "
                        + "VALUES (100, 'DOC', 101, 1, 'Import Storage Test', 1073741824)");
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
    }

    @Test
    void shouldReuseUploadedFileAssetOnImport() throws Exception {
        Long fileAssetId = upload("report.txt", "text/plain",
                TEXT_CONTENT.getBytes(StandardCharsets.UTF_8));

        ImportRequest req = new ImportRequest(
                WORKSPACE_ID, OPERATOR_ID, null, null, null,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, TEXT_CONTENT, null);
        req.setFileAssetId(fileAssetId);

        ImportResult result = importController.importDocument(req);

        assertNotNull(result.getDocumentId());
        assertNotNull(result.getDataRecordId());
        assertEquals(1, count("file_asset"));
        assertEquals(fileAssetId, jdbcTemplate.queryForObject(
                "SELECT file_asset_id FROM document WHERE id = ?",
                Long.class, result.getDocumentId()));

        String storedPayload = jdbcTemplate.queryForObject(
                "SELECT payload FROM data_record WHERE id = ?",
                String.class, result.getDataRecordId());
        assertEquals(
                objectMapper.readValue(TEXT_CONTENT, Map.class),
                objectMapper.readValue(storedPayload, Map.class));

        assertEquals(1, count("import_operation"));
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM file_asset WHERE id = ?", String.class, fileAssetId);
        assertNotNull(objectKey);
        assertFalse(objectKey.isBlank());

        // fileName/mime/sizeBytes 为空时从已上传的 file_asset 回填到 import_operation
        assertEquals("report.txt", jdbcTemplate.queryForObject(
                "SELECT file_name FROM import_operation", String.class));
        assertEquals("text/plain", jdbcTemplate.queryForObject(
                "SELECT mime FROM import_operation", String.class));
        assertEquals((long) TEXT_CONTENT.getBytes(StandardCharsets.UTF_8).length,
                jdbcTemplate.queryForObject("SELECT size_bytes FROM import_operation", Long.class));
    }

    @Test
    void shouldRejectMissingFileAssetAndLeaveTablesUnchanged() {
        ImportRequest req = new ImportRequest(
                WORKSPACE_ID, OPERATOR_ID, "missing.txt", "text/plain", 10L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, "{\"title\":\"Missing\"}", null);
        req.setFileAssetId(99999L);

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, () -> importController.importDocument(req));
        assertEquals("file_asset not found or has no stored object: 99999", error.getMessage());

        assertEquals(0, count("file_asset"));
        assertEquals(0, count("document"));
        assertEquals(0, count("data_record"));
        assertEquals(0, count("import_operation"));
    }

    @Test
    void shouldKeepLegacyImportWithoutFileAssetId() {
        ImportRequest req = new ImportRequest(
                WORKSPACE_ID, OPERATOR_ID, "legacy.txt", "text/plain", 12L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, "{\"title\":\"Legacy\"}", null);

        ImportResult result = importController.importDocument(req);

        assertNotNull(result.getDocumentId());
        assertEquals(1, count("file_asset"));
        Long newFileAssetId = jdbcTemplate.queryForObject("SELECT id FROM file_asset", Long.class);
        assertNotNull(newFileAssetId);
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM file_asset WHERE id = ?", String.class, newFileAssetId);
        assertNull(objectKey);
        assertEquals(newFileAssetId, jdbcTemplate.queryForObject(
                "SELECT file_asset_id FROM document WHERE id = ?",
                Long.class, result.getDocumentId()));
    }

    @Test
    void shouldImportUploadedPngWithoutPayloadAsEmptyJson() {
        Long imageAssetId = upload("pic.png", "image/png", PNG_BYTES);

        ImportRequest req = new ImportRequest(
                WORKSPACE_ID, OPERATOR_ID, null, null, null,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, null, null);
        req.setFileAssetId(imageAssetId);

        ImportResult result = importController.importDocument(req);

        assertNotNull(result.getDocumentId());
        assertEquals(1, count("file_asset"));
        assertEquals(1, count("document"));
        assertEquals(1, count("data_record"));
        assertEquals("{}", jdbcTemplate.queryForObject(
                "SELECT payload FROM data_record WHERE id = ?",
                String.class, result.getDataRecordId()));
        assertEquals("pic.png", jdbcTemplate.queryForObject(
                "SELECT title FROM document WHERE id = ?", String.class, result.getDocumentId()));
        assertEquals("pic.png", jdbcTemplate.queryForObject(
                "SELECT file_name FROM import_operation", String.class));
        assertEquals("image/png", jdbcTemplate.queryForObject(
                "SELECT mime FROM import_operation", String.class));
        assertEquals((long) PNG_BYTES.length, jdbcTemplate.queryForObject(
                "SELECT size_bytes FROM import_operation", Long.class));
    }

    private Long upload(String fileName, String mime, byte[] bytes) {
        MockMultipartFile file = new MockMultipartFile("file", fileName, mime, bytes);
        Map<String, Object> uploaded = fileController.upload(file, WORKSPACE_ID, OPERATOR_ID);
        Object fileAssetId = uploaded.get("fileAssetId");
        assertNotNull(fileAssetId);
        return ((Number) fileAssetId).longValue();
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
