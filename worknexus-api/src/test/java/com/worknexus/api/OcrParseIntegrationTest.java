package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.infra.ocr.OcrProvider;
import com.worknexus.infra.ocr.OcrResult;
import com.worknexus.infra.storage.StorageService;
import com.worknexus.pipeline.ParseStage;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@Import(OcrParseIntegrationTest.OcrTestConfig.class)
class OcrParseIntegrationTest {

    private static final byte[] PNG_BYTES = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        'W', '7', '-', '5', '-', 'p', 'n', 'g'
    };

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ParseStage parseStage;

    @Autowired
    private StorageService storageService;

    @Autowired
    private CountingOcrProvider ocrProvider;

    private Long fileAssetId;
    private Long documentId;
    private Long dataRecordId;
    private String objectKey;

    @AfterEach
    void cleanUp() {
        if (dataRecordId != null) {
            jdbcTemplate.update("DELETE FROM data_record WHERE id = ?", dataRecordId);
        }
        if (documentId != null) {
            jdbcTemplate.update("DELETE FROM document WHERE id = ?", documentId);
        }
        if (fileAssetId != null) {
            jdbcTemplate.update("DELETE FROM file_asset WHERE id = ?", fileAssetId);
        }
        if (objectKey != null) {
            storageService.delete(objectKey);
        }
        fileAssetId = null;
        documentId = null;
        dataRecordId = null;
        objectKey = null;
    }

    @Test
    void shouldWriteOcrResultIntoPayloadAndSkipSecondRun() throws Exception {
        objectKey = storageService.put(
                "ocr-test/scan-" + UUID.randomUUID() + ".png", PNG_BYTES, "image/png");
        fileAssetId = insertFileAsset(objectKey);
        documentId = insertDocument(fileAssetId);
        dataRecordId = insertDataRecord(documentId, "{\"title\":\"scan.png\"}");

        ParsedDoc first = parseStage.parse(dataRecordId);

        assertNotNull(first);
        assertEquals("OCR_TEST", first.getDocType());
        assertTrue(first.getNormalizedText().contains("ocrText"));
        assertTrue(first.getNormalizedText().contains("扫描件识别文本"));
        assertEquals(1, ocrProvider.calls.get());

        String storedPayload = jdbcTemplate.queryForObject(
                "SELECT payload FROM data_record WHERE id = ?", String.class, dataRecordId);
        Map<?, ?> payload = objectMapper.readValue(storedPayload, Map.class);
        assertEquals("扫描件识别文本", payload.get("ocrText"));
        assertEquals(List.of(List.of("项目", "金额")), payload.get("tableRows"));
        assertEquals("scan.png", payload.get("title"));

        ParsedDoc second = parseStage.parse(dataRecordId);

        assertTrue(second.getNormalizedText().contains("扫描件识别文本"));
        assertEquals(1, ocrProvider.calls.get());
    }

    private Long insertFileAsset(String key) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO file_asset (workspace_id, uploader_id, file_name, mime, "
                            + "size_bytes, object_key, created_at) "
                            + "VALUES (1, 1, 'scan.png', 'image/png', ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setInt(1, PNG_BYTES.length);
            ps.setString(2, key);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private Long insertDocument(Long assetId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO document (file_asset_id, workspace_id, title, status, created_at) "
                            + "VALUES (?, 1, 'scan.png', 'PENDING', NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, assetId);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private Long insertDataRecord(Long docId, String payload) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO data_record (document_id, workspace_id, schema_code, payload, "
                            + "source_type, version, is_latest, created_at) "
                            + "VALUES (?, 1, 'OCR_TEST', ?, 'UPLOAD_DOC', 1, 1, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, docId);
            ps.setString(2, payload);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    @TestConfiguration
    static class OcrTestConfig {

        @Bean
        @Primary
        CountingOcrProvider countingOcrProvider() {
            return new CountingOcrProvider();
        }
    }

    static class CountingOcrProvider implements OcrProvider {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public OcrResult recognize(byte[] bytes, String mime) {
            calls.incrementAndGet();
            return new OcrResult(
                    "扫描件识别文本",
                    List.of("扫描件识别文本"),
                    List.of(List.of("项目", "金额")));
        }
    }
}
