package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.ClassifyOnlyService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class ClassifyOnlyIntegrationTest {

    private static final String TEST_CATEGORY_NAME = "W2TEST_CAT";
    private static final String RULE_EXPR =
            "{\"and\":[{\"field\":\"doc_type\",\"op\":\"==\",\"value\":\"周报表\"}]}";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private ClassifyOnlyService classifyOnlyService;

    @BeforeEach
    void cleanTablesAndTestCategory() {
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM archive_record");
        jdbcTemplate.update("DELETE FROM process_task");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM category WHERE name = ?", TEST_CATEGORY_NAME);
    }

    @Test
    void shouldRunClassifyOnlyPipelineToDoneAndArchiveRuleCategory() {
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, ?, ?, ?, 1)",
                TEST_CATEGORY_NAME, 1, RULE_EXPR);
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = ?", Long.class, TEST_CATEGORY_NAME);
        assertNotNull(categoryId);

        String traceId = UUID.randomUUID().toString();
        String payload = "{\"doc_type\":\"周报表\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                501L, 601L, "w2test.csv", "text/csv", 128L,
                SourceType.IMPORT_STRUCT, PipelineCode.CLASSIFY_ONLY, payload, traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());

        Long taskId = classifyOnlyService.runClassifyOnly(imported.getDataRecordId(), traceId);
        assertNotNull(taskId);

        assertEquals("CLASSIFY_ONLY", jdbcTemplate.queryForObject(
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
        assertEquals(3, steps.size());
        assertEquals(
                List.of("PARSE", "CLASSIFY", "ARCHIVE"),
                steps.stream().map(row -> String.valueOf(row.get("step_name"))).toList());
        for (Map<String, Object> step : steps) {
            assertEquals("SUCCESS", step.get("status"));
            assertTrue(((Number) step.get("duration_ms")).intValue() >= 0);
        }

        assertEquals(1, count("archive_record"));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM archive_record", Long.class));
        assertEquals("RULE", jdbcTemplate.queryForObject(
                "SELECT basis_type FROM archive_record", String.class));
        String storedRuleExpr = jdbcTemplate.queryForObject(
                "SELECT rule_expr FROM category WHERE id = ?", String.class, categoryId);
        assertNotNull(storedRuleExpr);
        assertEquals(storedRuleExpr, jdbcTemplate.queryForObject(
                "SELECT basis_ref FROM archive_record", String.class));
        BigDecimal confidence = jdbcTemplate.queryForObject(
                "SELECT confidence FROM archive_record", BigDecimal.class);
        assertNotNull(confidence);
        assertEquals(0, confidence.compareTo(BigDecimal.ONE));

        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?",
                Long.class, imported.getDataRecordId()));
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
