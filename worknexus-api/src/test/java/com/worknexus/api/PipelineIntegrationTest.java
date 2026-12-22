package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.PipelineOrchestrator;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class PipelineIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @BeforeEach
    void cleanTables() {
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
    void shouldRunFullPipelineToDoneAndWriteStepsAndArchive() {
        String traceId = UUID.randomUUID().toString();
        String payload = "{\"doc_type\":\"周报表\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                300L, 400L, "pipeline.docx", "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, payload, traceId);
        ImportResult imported = importService.importDocument(req);

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);

        assertNotNull(taskId);
        assertEquals("FULL_PIPELINE", jdbcTemplate.queryForObject(
                "SELECT pipeline_code FROM process_task WHERE id = ?", String.class, taskId));
        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        assertEquals(traceId, jdbcTemplate.queryForObject(
                "SELECT trace_id FROM process_task WHERE id = ?", String.class, taskId));
        assertEquals(imported.getDataRecordId(), jdbcTemplate.queryForObject(
                "SELECT data_record_id FROM process_task WHERE id = ?", Long.class, taskId));

        List<Map<String, Object>> steps = jdbcTemplate.queryForList(
                "SELECT step_name, status, duration_ms FROM task_step WHERE task_id = ? ORDER BY id",
                taskId);
        assertEquals(5, steps.size());
        Set<String> stepNames = steps.stream()
                .map(row -> String.valueOf(row.get("step_name")))
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("PARSE", "RECONSTRUCT", "VALIDATE", "CLASSIFY", "ARCHIVE"), stepNames);
        for (Map<String, Object> step : steps) {
            assertEquals("SUCCESS", step.get("status"));
            assertTrue(((Number) step.get("duration_ms")).intValue() >= 0);
        }

        assertEquals(1, count("archive_record"));
        assertEquals("RULE", jdbcTemplate.queryForObject(
                "SELECT basis_type FROM archive_record", String.class));
        assertEquals(imported.getDataRecordId(), jdbcTemplate.queryForObject(
                "SELECT data_record_id FROM archive_record", Long.class));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT category_id FROM archive_record", Long.class));
        BigDecimal confidence = jdbcTemplate.queryForObject(
                "SELECT confidence FROM archive_record", BigDecimal.class);
        assertNotNull(confidence);
        assertEquals(0, confidence.compareTo(BigDecimal.ZERO));
    }

    @Test
    void shouldMatchCategoryRuleAndArchiveWithRuleConfidence() {
        String traceId = UUID.randomUUID().toString();
        String ruleExpr = "{\"and\":[{\"field\":\"doc_type\",\"op\":\"==\",\"value\":\"周报表\"}]}";
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, ?, ?, ?, 1)",
                "周报分类", 1, ruleExpr);
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = ?", Long.class, "周报分类");

        String payload = "{\"doc_type\":\"周报表\",\"amount\":200}";
        ImportRequest req = new ImportRequest(
                301L, 401L, "pipeline-rule.docx", "application/pdf", 1024L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, payload, traceId);
        ImportResult imported = importService.importDocument(req);

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);

        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        assertEquals(1, count("archive_record"));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM archive_record", Long.class));
        BigDecimal confidence = jdbcTemplate.queryForObject(
                "SELECT confidence FROM archive_record", BigDecimal.class);
        assertNotNull(confidence);
        assertEquals(0, confidence.compareTo(BigDecimal.ONE));
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
