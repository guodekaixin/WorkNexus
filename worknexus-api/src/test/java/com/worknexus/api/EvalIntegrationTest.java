package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.eval.EvalRunException;
import com.worknexus.eval.EvalService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class EvalIntegrationTest {

    private static final String GOLD_PAYLOAD =
            "{\"doc_type\":\"周报表\",\"infoPoints\":[\"A\",\"B\"]}";
    private static final String FULL_CANDIDATE_PAYLOAD =
            "{\"doc_type\":\"周报表\",\"amount\":100,\"sourceMapping\":["
                    + "{\"source\":\"A\",\"field\":\"doc_type\"},"
                    + "{\"source\":\"B\",\"field\":\"amount\"}]}";
    private static final String HALF_CANDIDATE_PAYLOAD =
            "{\"doc_type\":\"周报表\",\"amount\":100,\"sourceMapping\":["
                    + "{\"source\":\"A\",\"field\":\"doc_type\"}]}";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EvalService evalService;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM eval_run");
        jdbcTemplate.update("DELETE FROM eval_dataset");
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM agent_step");
        jdbcTemplate.update("DELETE FROM agent_run");
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM process_task");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM category");
    }

    @Test
    void shouldComputePerfectFidelityAndClassifyAccuracy() {
        Long categoryId = insertCategory("W4EVAL_全命中");
        for (int i = 0; i < 2; i++) {
            Long docId = insertDocument();
            insertDataRecord(docId, FULL_CANDIDATE_PAYLOAD, categoryId);
            insertEvalDataset(docId, GOLD_PAYLOAD, categoryId, 0);
        }

        EvalService.EvalRun run = evalService.runEval("prompt-v1", "stub-model", false);

        assertNotNull(run.id());
        assertEquals(2, run.datasetSize());
        assertEquals(1.0, run.fidelity(), 1e-6);
        assertEquals(1.0, run.classifyAccuracy(), 1e-6);
        assertEquals(0.0, run.reviewRate(), 1e-6);
        assertEquals(0.0, run.agentClosureRate(), 1e-6);
        assertEquals(0.0, run.costPerDoc(), 1e-6);
        assertNull(run.baselineRunId());
        assertEquals(1, countAll("eval_run"));
    }

    @Test
    void shouldBlockRegressionAndRollbackEvalRun() {
        Long categoryId = insertCategory("W4EVAL_回归");
        for (int i = 0; i < 2; i++) {
            Long docId = insertDocument();
            insertDataRecord(docId, FULL_CANDIDATE_PAYLOAD, categoryId);
            insertEvalDataset(docId, GOLD_PAYLOAD, categoryId, 0);
        }

        EvalService.EvalRun baseline = evalService.runEval("prompt-v1", "stub-model", false);
        assertEquals(1.0, baseline.fidelity(), 1e-6);
        assertEquals(1, countAll("eval_run"));

        jdbcTemplate.update("UPDATE data_record SET payload = ?", HALF_CANDIDATE_PAYLOAD);

        EvalRunException ex = assertThrows(EvalRunException.class,
                () -> evalService.runEval("prompt-v1", "stub-model", false));
        assertTrue(ex.getMessage().contains("回归阻断"));
        assertEquals(1, countAll("eval_run"));
    }

    @Test
    void shouldRunOnlyHoldoutSamplesWhenHoldoutOnly() {
        Long categoryId = insertCategory("W4EVAL_保留集");
        for (int i = 0; i < 2; i++) {
            Long docId = insertDocument();
            insertDataRecord(docId, FULL_CANDIDATE_PAYLOAD, categoryId);
            insertEvalDataset(docId, GOLD_PAYLOAD, categoryId, 0);
        }
        Long holdoutDocId = insertDocument();
        insertDataRecord(holdoutDocId, FULL_CANDIDATE_PAYLOAD, categoryId);
        insertEvalDataset(holdoutDocId, GOLD_PAYLOAD, categoryId, 1);

        EvalService.EvalRun holdoutRun = evalService.runEval("prompt-v1", "stub-model", true);

        assertEquals(1, holdoutRun.datasetSize());
        assertEquals(1.0, holdoutRun.fidelity(), 1e-6);
        assertEquals(1.0, holdoutRun.classifyAccuracy(), 1e-6);
        assertEquals(1, countAll("eval_run"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT dataset_size FROM eval_run WHERE id = ?",
                Integer.class, holdoutRun.id()));

        EvalService.EvalRun allRun = evalService.runEval("prompt-v1", "stub-model", false);
        assertEquals(3, allRun.datasetSize());
        assertEquals(holdoutRun.id(), allRun.baselineRunId());
        assertEquals(2, countAll("eval_run"));
    }

    private Long insertCategory(String name) {
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, ?, 1, NULL, 1)",
                name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = ?", Long.class, name);
    }

    private Long insertDocument() {
        String traceId = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "INSERT INTO import_operation (operator_id, file_name, mime, size_bytes, "
                        + "import_mode, result, trace_id, created_at) "
                        + "VALUES (1, 'eval.csv', 'text/csv', 128, 'FULL_PIPELINE', "
                        + "'SUCCESS', ?, NOW())",
                traceId);
        jdbcTemplate.update(
                "INSERT INTO document (workspace_id, doc_type, title, status, created_at) "
                        + "VALUES (1, '周报表', 'eval.csv', 'ARCHIVED', NOW())");
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM document", Long.class);
    }

    private Long insertDataRecord(Long docId, String payload, Long categoryId) {
        jdbcTemplate.update(
                "INSERT INTO data_record (document_id, workspace_id, schema_code, payload, "
                        + "source_type, category_id, version, is_latest, created_at) "
                        + "VALUES (?, 1, 'DEFAULT', ?, 'IMPORT_STRUCT', ?, 1, 1, NOW())",
                docId, payload, categoryId);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM data_record", Long.class);
    }

    private Long insertEvalDataset(
            Long docId, String goldPayload, Long goldCategoryId, int isHoldout) {
        jdbcTemplate.update(
                "INSERT INTO eval_dataset (doc_id, gold_payload, gold_category_id, source, "
                        + "is_holdout) VALUES (?, ?, ?, '人工标注', ?)",
                docId, goldPayload, goldCategoryId, isHoldout);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM eval_dataset", Long.class);
    }

    private int countAll(String table) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
