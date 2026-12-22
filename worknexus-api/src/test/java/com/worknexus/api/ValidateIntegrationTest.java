package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.PipelineOrchestrator;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class ValidateIntegrationTest {

    /** sourceMapping 覆盖率 2/4=0.5，低于 LOSSLESS_THRESHOLD=0.8，触发 INFO_LOSS。 */
    private static final String LOSSY_PAYLOAD = "{"
            + "\"doc_type\":\"周报表\",\"amount\":100,\"sourceMapping\":["
            + "{\"source\":\"本周完成项目A\",\"field\":\"doc_type\"},"
            + "{\"source\":\"投入金额100元\",\"field\":\"amount\"},"
            + "{\"source\":\"遗漏的信息点一\"},"
            + "{\"source\":\"遗漏的信息点二\",\"field\":\"\"}"
            + "]}";

    private static final String VALID_PAYLOAD = "{"
            + "\"doc_type\":\"月报表\",\"amount\":250,\"sourceMapping\":["
            + "{\"source\":\"月度完成情况\",\"field\":\"doc_type\"},"
            + "{\"source\":\"投入金额250元\",\"field\":\"amount\"}"
            + "]}";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM agent_step");
        jdbcTemplate.update("DELETE FROM agent_run");
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM archive_record");
        jdbcTemplate.update("DELETE FROM process_task");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM category");
    }

    @Test
    void shouldRetryAtMostTwiceThenMoveToManualReviewForLossyPayload() {
        String traceId = UUID.randomUUID().toString();
        ImportRequest req = new ImportRequest(
                901L, 1001L, "validate-lossy.docx", "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, LOSSY_PAYLOAD, traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);
        assertNotNull(taskId);

        int exceptionRuns = countRows(
                "SELECT COUNT(*) FROM agent_run WHERE task_id = ? AND trigger_reason = ?",
                taskId, "EXCEPTION");
        assertTrue(exceptionRuns > 0, "AgentRuntime should be triggered with EXCEPTION");
        assertTrue(exceptionRuns <= 2, "validation retries must not exceed 2");

        assertEquals(1, countRows(
                "SELECT COUNT(*) FROM agent_run WHERE task_id = ? AND trigger_reason = ?",
                taskId, "RECONSTRUCT"));
        assertEquals("MANUAL_REVIEW", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT finished_at FROM process_task WHERE id = ?", Object.class, taskId));

        assertEquals(1, countRows(
                "SELECT COUNT(*) FROM review_queue WHERE data_record_id = ? AND reason = ?",
                imported.getDataRecordId(), "AGENT_FAIL"));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE data_record_id = ? AND reason = ?",
                String.class, imported.getDataRecordId(), "AGENT_FAIL"));
        assertEquals(imported.getDocumentId(), jdbcTemplate.queryForObject(
                "SELECT document_id FROM review_queue WHERE data_record_id = ? AND reason = ?",
                Long.class, imported.getDataRecordId(), "AGENT_FAIL"));
        assertEquals(0, countAll("archive_record"));
    }

    @Test
    void shouldCompleteToDoneForValidPayload() {
        String traceId = UUID.randomUUID().toString();
        ImportRequest req = new ImportRequest(
                902L, 1002L, "validate-valid.docx", "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, VALID_PAYLOAD, traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);
        assertNotNull(taskId);

        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        assertEquals(5, countRows(
                "SELECT COUNT(*) FROM task_step WHERE task_id = ?", taskId));
        assertEquals(1, countAll("archive_record"));
        assertEquals(0, countRows(
                "SELECT COUNT(*) FROM agent_run WHERE task_id = ? AND trigger_reason = ?",
                taskId, "EXCEPTION"));
        assertEquals(0, countAll("review_queue"));
    }

    private int countRows(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private int countAll(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
