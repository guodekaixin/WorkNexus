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
import com.worknexus.pipeline.SmartClassifyService;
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
class SmartClassifyIntegrationTest {

    private static final String RULE_CATEGORY_NAME = "W3TEST_RULE_周报";
    private static final String RULE_EXPR =
            "{\"and\":[{\"field\":\"doc_type\",\"op\":\"==\",\"value\":\"周报表\"}]}";
    private static final String MODEL_CATEGORY_NAME = "W3TEST_月度月报类";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private SmartClassifyService smartClassifyService;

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
    void shouldClassifyByRuleWhenRuleMatches() {
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, ?, 1, ?, 1)",
                RULE_CATEGORY_NAME, RULE_EXPR);
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = ?", Long.class, RULE_CATEGORY_NAME);
        assertNotNull(categoryId);

        ImportResult imported = importDoc(11L, "w3-rule.csv", "周报表", UUID.randomUUID().toString());
        Long dataRecordId = imported.getDataRecordId();
        String traceId = UUID.randomUUID().toString();

        SmartClassifyService.SmartClassifyResult result =
                smartClassifyService.classify(dataRecordId, traceId);
        assertEquals(categoryId, result.categoryId());
        assertEquals("RULE", result.basisType());
        assertTrue(result.confidence() > 0);
        assertEquals(false, result.needHuman());

        assertEquals(1, countRows("archive_record", "data_record_id = ?", dataRecordId));
        assertEquals("RULE", jdbcTemplate.queryForObject(
                "SELECT basis_type FROM archive_record WHERE data_record_id = ?",
                String.class, dataRecordId));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM archive_record WHERE data_record_id = ?",
                Long.class, dataRecordId));
        String basisRef = jdbcTemplate.queryForObject(
                "SELECT basis_ref FROM archive_record WHERE data_record_id = ?",
                String.class, dataRecordId);
        assertNotNull(basisRef);
        assertTrue(basisRef.contains("rule_expr"));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId));
        assertEquals(1, countRows("task_step", "step_name = ?", "CLASSIFY"));
        assertEquals(0, countRows("review_queue", "data_record_id = ?", dataRecordId));
    }

    @Test
    void shouldFallbackToModelWhenRuleMisses() {
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, ?, 1, NULL, 1)",
                MODEL_CATEGORY_NAME);
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = ?", Long.class, MODEL_CATEGORY_NAME);
        assertNotNull(categoryId);

        ImportResult imported = importDoc(12L, "w3-model.csv", "月报", UUID.randomUUID().toString());
        Long dataRecordId = imported.getDataRecordId();
        String traceId = UUID.randomUUID().toString();

        SmartClassifyService.SmartClassifyResult result =
                smartClassifyService.classify(dataRecordId, traceId);
        assertEquals(categoryId, result.categoryId());
        assertEquals("MODEL", result.basisType());
        assertEquals(0.75, result.confidence(), 0.0001);
        assertEquals(false, result.needHuman());

        assertEquals(1, countRows("archive_record", "data_record_id = ?", dataRecordId));
        assertEquals("MODEL", jdbcTemplate.queryForObject(
                "SELECT basis_type FROM archive_record WHERE data_record_id = ?",
                String.class, dataRecordId));
        BigDecimal confidence = jdbcTemplate.queryForObject(
                "SELECT confidence FROM archive_record WHERE data_record_id = ?",
                BigDecimal.class, dataRecordId);
        assertNotNull(confidence);
        assertEquals(0, confidence.compareTo(new BigDecimal("0.75")));
        String basisRef = jdbcTemplate.queryForObject(
                "SELECT basis_ref FROM archive_record WHERE data_record_id = ?",
                String.class, dataRecordId);
        assertNotNull(basisRef);
        assertTrue(basisRef.contains("月报"));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId));
        assertEquals(1, countRows("task_step", "step_name = ?", "CLASSIFY"));
    }

    @Test
    void shouldEscalateToHumanWhenRuleAndModelMiss() {
        ImportResult imported = importDoc(
                13L, "w3-human.csv", "未知类型", UUID.randomUUID().toString());
        Long dataRecordId = imported.getDataRecordId();
        String traceId = UUID.randomUUID().toString();

        SmartClassifyService.SmartClassifyResult result =
                smartClassifyService.classify(dataRecordId, traceId);
        assertNull(result.categoryId());
        assertNull(result.basisType());
        assertEquals(true, result.needHuman());

        List<Map<String, Object>> reviews = jdbcTemplate.queryForList(
                "SELECT reason, status FROM review_queue WHERE data_record_id = ?", dataRecordId);
        assertEquals(1, reviews.size());
        assertEquals("CLASSIFY_UNCERTAIN", reviews.get(0).get("reason"));
        assertEquals("PENDING", reviews.get(0).get("status"));
        assertEquals(0, countRows("archive_record", "data_record_id = ?", dataRecordId));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId));
        assertEquals(1, countRows("task_step", "step_name = ?", "CLASSIFY"));
    }

    private ImportResult importDoc(Long operatorId, String fileName, String docType, String traceId) {
        String payload = "{\"doc_type\":\"" + docType + "\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                operatorId, operatorId + 100L, fileName, "text/csv", 128L,
                SourceType.IMPORT_STRUCT, PipelineCode.CLASSIFY_ONLY, payload, traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());
        return imported;
    }

    private int countRows(String table, String where, Object... args) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + where, Integer.class, args);
        return value == null ? 0 : value;
    }
}
