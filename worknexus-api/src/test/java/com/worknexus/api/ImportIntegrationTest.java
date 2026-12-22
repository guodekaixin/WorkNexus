package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.domain.imports.DocumentImportedEvent;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.DocumentImportedRecorder;
import com.worknexus.infra.imports.ImportService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class ImportIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private DocumentImportedRecorder recorder;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM import_operation");
        recorder.clear();
    }

    @Test
    void shouldCommitFourTablesAndPublishEventForUploadDoc() {
        String traceId = UUID.randomUUID().toString();
        String payload = "{\"doc_type\":\"周报表\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                100L, 200L, "weekly-report.docx", "application/pdf",
                1234L, SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, payload, traceId);

        ImportResult result = importService.importDocument(req);

        assertNotNull(result.getDocumentId());
        assertNotNull(result.getDataRecordId());
        assertEquals(1, count("file_asset"));
        assertEquals(1, count("document"));
        assertEquals(1, count("data_record"));
        assertEquals(1, count("import_operation"));

        Long fileAssetId = jdbcTemplate.queryForObject("SELECT id FROM file_asset", Long.class);
        Long documentId = jdbcTemplate.queryForObject("SELECT id FROM document", Long.class);
        Long documentAssetId = jdbcTemplate.queryForObject(
                "SELECT file_asset_id FROM document WHERE id = ?", Long.class, documentId);
        assertEquals(fileAssetId, documentAssetId);
        assertEquals(result.getDocumentId(), documentId);

        Long dataRecordDocumentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, result.getDataRecordId());
        assertEquals(documentId, dataRecordDocumentId);
        assertEquals("UPLOAD_DOC", jdbcTemplate.queryForObject(
                "SELECT source_type FROM data_record WHERE id = ?", String.class, result.getDataRecordId()));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT version FROM data_record WHERE id = ?", Integer.class, result.getDataRecordId()));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT is_latest FROM data_record WHERE id = ?", Integer.class, result.getDataRecordId()));
        assertEquals("周报表", jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.doc_type')) FROM data_record WHERE id = ?",
                String.class, result.getDataRecordId()));

        assertEquals("SUCCESS", jdbcTemplate.queryForObject(
                "SELECT result FROM import_operation WHERE trace_id = ?", String.class, traceId));
        assertEquals("FULL_PIPELINE", jdbcTemplate.queryForObject(
                "SELECT import_mode FROM import_operation WHERE trace_id = ?", String.class, traceId));

        assertEquals(1, recorder.getEvents().size());
        DocumentImportedEvent event = recorder.getLastEvent();
        assertNotNull(event);
        assertEquals(result.getDataRecordId(), event.getDataRecordId());
        assertEquals(PipelineCode.FULL_PIPELINE, event.getImportMode());
    }

    @Test
    void shouldSkipDocumentForImportStruct() {
        String traceId = UUID.randomUUID().toString();
        String payload = "{\"doc_type\":\"周报表\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                101L, 201L, "records.csv", "text/csv", 256L,
                SourceType.IMPORT_STRUCT, PipelineCode.CLASSIFY_ONLY, payload, traceId);

        ImportResult result = importService.importDocument(req);

        assertNull(result.getDocumentId());
        assertNotNull(result.getDataRecordId());
        assertEquals(1, count("file_asset"));
        assertEquals(0, count("document"));
        assertEquals(1, count("data_record"));
        assertEquals(1, count("import_operation"));

        assertNull(jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, result.getDataRecordId()));
        assertEquals("IMPORT_STRUCT", jdbcTemplate.queryForObject(
                "SELECT source_type FROM data_record WHERE id = ?", String.class, result.getDataRecordId()));
        assertEquals("SUCCESS", jdbcTemplate.queryForObject(
                "SELECT result FROM import_operation WHERE trace_id = ?", String.class, traceId));

        assertEquals(1, recorder.getEvents().size());
        DocumentImportedEvent event = recorder.getLastEvent();
        assertNotNull(event);
        assertEquals(result.getDataRecordId(), event.getDataRecordId());
        assertEquals(PipelineCode.CLASSIFY_ONLY, event.getImportMode());
    }

    @Test
    void shouldRollbackAllTablesAndNotPublishEventWhenFileNameTooLong() {
        String traceId = UUID.randomUUID().toString();
        String longFileName = "a".repeat(300);
        ImportRequest req = new ImportRequest(
                102L, 202L, longFileName, "application/pdf", 512L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, "{\"doc_type\":\"周报表\"}", traceId);

        assertThrows(DataIntegrityViolationException.class, () -> importService.importDocument(req));

        assertEquals(0, count("file_asset"));
        assertEquals(0, count("document"));
        assertEquals(0, count("data_record"));
        assertEquals(0, count("import_operation"));
        assertTrue(recorder.getEvents().isEmpty());
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
