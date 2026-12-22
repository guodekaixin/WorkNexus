package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.files.FileController;
import com.worknexus.common.TraceContext;
import com.worknexus.infra.storage.InMemoryStorageService;
import com.worknexus.infra.storage.StorageService;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

@SpringBootTest
class StorageIntegrationTest {

    private static final byte[] PNG_BYTES = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        'W', '7', '-', '1', '-', 'p', 'n', 'g'
    };

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StorageService storageService;

    @Autowired
    private FileController fileController;

    private static final long TEST_WORKSPACE_ID = 99001L;

    @BeforeEach
    void prepareFixture() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM workspace WHERE id = " + TEST_WORKSPACE_ID);
        jdbcTemplate.update(
                "INSERT INTO workspace (id, type, owner_id, dept_id, name, quota_bytes) "
                        + "VALUES (" + TEST_WORKSPACE_ID + ", 'DOC', 101, 1, 'Demo', 1073741824)");
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM workspace WHERE id = " + TEST_WORKSPACE_ID);
    }

    @Test
    void shouldUploadStoreObjectWriteAuditAndServeUrlAndMetadata() {
        assertTrue(storageService instanceof InMemoryStorageService);
        TraceContext.set("trace-w7-1-upload");

        MockMultipartFile file =
                new MockMultipartFile("file", "pic.png", "image/png", PNG_BYTES);
        Map<String, Object> uploaded = fileController.upload(file, TEST_WORKSPACE_ID, 101L);

        Long fileAssetId = ((Number) uploaded.get("fileAssetId")).longValue();
        String objectKey = (String) uploaded.get("objectKey");
        assertNotNull(fileAssetId);
        assertNotNull(objectKey);
        assertTrue(objectKey.startsWith("w/99001/"));
        assertTrue(objectKey.endsWith(".png"));
        assertEquals(PNG_BYTES.length, ((Number) uploaded.get("sizeBytes")).intValue());
        assertEquals("pic.png", uploaded.get("fileName"));
        assertEquals("image/png", uploaded.get("mime"));
        assertEquals("worknexus", uploaded.get("bucket"));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT workspace_id, uploader_id, file_name, mime, size_bytes, object_key, bucket "
                        + "FROM file_asset WHERE id = ?",
                fileAssetId);
        assertEquals(TEST_WORKSPACE_ID, ((Number) row.get("workspace_id")).longValue());
        assertEquals(101L, ((Number) row.get("uploader_id")).longValue());
        assertEquals("pic.png", row.get("file_name"));
        assertEquals("image/png", row.get("mime"));
        assertEquals(PNG_BYTES.length, ((Number) row.get("size_bytes")).intValue());
        assertEquals(objectKey, row.get("object_key"));
        assertEquals(uploaded.get("bucket"), row.get("bucket"));

        assertTrue(storageService.exists(objectKey));
        assertArrayEquals(PNG_BYTES, storageService.get(objectKey));

        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT operator_id, action, target_type, target_id, trace_id "
                        + "FROM audit_log WHERE action = 'FILE_UPLOAD'");
        assertEquals(101L, ((Number) audit.get("operator_id")).longValue());
        assertEquals("FILE", audit.get("target_type"));
        assertEquals(fileAssetId, ((Number) audit.get("target_id")).longValue());
        assertEquals(TraceContext.current(), audit.get("trace_id"));
        assertEquals("trace-w7-1-upload", audit.get("trace_id"));

        Map<String, Object> urlResponse = fileController.getUrl(fileAssetId, 300);
        String url = (String) urlResponse.get("url");
        assertNotNull(url);
        assertFalse(url.isBlank());
        assertTrue(url.contains("expires="));
        assertEquals(300, ((Number) urlResponse.get("expiresSeconds")).intValue());

        Map<String, Object> metadata = fileController.metadata(fileAssetId);
        assertEquals(fileAssetId, ((Number) metadata.get("id")).longValue());
        assertEquals(TEST_WORKSPACE_ID, ((Number) metadata.get("workspaceId")).longValue());
        assertEquals(101L, ((Number) metadata.get("uploaderId")).longValue());
        assertEquals("pic.png", metadata.get("fileName"));
        assertEquals("image/png", metadata.get("mime"));
        assertEquals(PNG_BYTES.length, ((Number) metadata.get("sizeBytes")).intValue());
        assertEquals(objectKey, metadata.get("objectKey"));
        assertEquals(uploaded.get("bucket"), metadata.get("bucket"));
        assertNotNull(metadata.get("createdAt"));
    }

    @Test
    void shouldRejectDisallowedExtension() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "bad.exe", "application/octet-stream",
                "MZ".getBytes(StandardCharsets.UTF_8));

        assertThrows(IllegalArgumentException.class, () -> fileController.upload(file, TEST_WORKSPACE_ID, 101L));

        assertEquals(0, count("file_asset"));
        assertEquals(0, count("audit_log"));
    }

    @Test
    void shouldRejectWhenWorkspaceQuotaExceeded() {
        jdbcTemplate.update(
                "UPDATE workspace SET quota_bytes = ? WHERE id = " + TEST_WORKSPACE_ID,
                PNG_BYTES.length - 1);
        MockMultipartFile file =
                new MockMultipartFile("file", "pic.png", "image/png", PNG_BYTES);

        assertThrows(IllegalArgumentException.class, () -> fileController.upload(file, TEST_WORKSPACE_ID, 101L));

        assertEquals(0, count("file_asset"));
        assertEquals(0, count("audit_log"));
    }

    @Test
    void shouldClampExpiresAndRejectMissingAsset() {
        MockMultipartFile file =
                new MockMultipartFile("file", "pic.png", "image/png", PNG_BYTES);
        Long fileAssetId =
                ((Number) fileController.upload(file, TEST_WORKSPACE_ID, 101L).get("fileAssetId")).longValue();

        assertEquals(60, ((Number) fileController.getUrl(fileAssetId, 10).get("expiresSeconds")).intValue());
        assertEquals(3600, ((Number) fileController.getUrl(fileAssetId, 9999).get("expiresSeconds")).intValue());
        assertTrue(((String) fileController.getUrl(fileAssetId, 10).get("url")).contains("expires=60"));

        IllegalArgumentException urlError = assertThrows(
                IllegalArgumentException.class, () -> fileController.getUrl(999999L, 300));
        assertEquals("file_asset not found: 999999", urlError.getMessage());
        IllegalArgumentException metaError = assertThrows(
                IllegalArgumentException.class, () -> fileController.metadata(999999L));
        assertEquals("file_asset not found: 999999", metaError.getMessage());
    }

    @Test
    void shouldServePresignedInMemoryUrlExactBytes() {
        MockMultipartFile file =
                new MockMultipartFile("file", "pic.png", "image/png", PNG_BYTES);
        Map<String, Object> uploaded = fileController.upload(file, TEST_WORKSPACE_ID, 101L);
        Long fileAssetId = ((Number) uploaded.get("fileAssetId")).longValue();
        String objectKey = (String) uploaded.get("objectKey");

        String url = (String) fileController.getUrl(fileAssetId, 300).get("url");
        assertEquals("/api/files/in-memory/" + objectKey + "?expires=300", url);

        String path = url.substring("/api/files".length());
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        String key = path.substring("/in-memory".length());
        ResponseEntity<byte[]> response = fileController.downloadInMemory(key);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, response.getHeaders().getContentType());
        assertArrayEquals(PNG_BYTES, response.getBody());

        ResponseEntity<byte[]> missing =
                fileController.downloadInMemory("/w/99001/missing/file.png");
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
