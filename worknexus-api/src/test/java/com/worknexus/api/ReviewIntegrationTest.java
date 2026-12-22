package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.pipeline.ReviewService;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class ReviewIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ReviewService reviewService;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM eval_dataset");
        jdbcTemplate.update("DELETE FROM experience_case");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM category");
    }

    @Test
    void shouldSubmitCorrectionAndWriteEvalDataset() {
        String traceId = UUID.randomUUID().toString();
        Long categoryId = insertCategory("W4TEST_周报");
        Long documentId = insertDocument(traceId);
        Long dataRecordId = insertDataRecord(documentId, "{\"doc_type\":\"周报表\",\"amount\":100}");
        Long reviewId = insertReview(documentId, dataRecordId, "CLASSIFY_UNCERTAIN", "PENDING");

        assertEquals(0, countAll("eval_dataset"));

        String humanPayload = "{\"doc_type\":\"周报表\",\"amount\":200}";
        String ruleExpr = "{\"and\":[{\"field\":\"doc_type\",\"op\":\"==\",\"value\":\"周报表\"}]}";
        ReviewService.SubmitResult result =
                reviewService.submit(reviewId, humanPayload, categoryId, ruleExpr);

        assertEquals("HANDLED", result.status());
        assertNotNull(result.evalDatasetId());
        assertEquals(1, countAll("eval_dataset"));
        Map<String, Object> evalRow = jdbcTemplate.queryForMap(
                "SELECT doc_id, gold_payload, gold_category_id, source, is_holdout "
                        + "FROM eval_dataset WHERE id = ?",
                result.evalDatasetId());
        assertEquals(documentId, ((Number) evalRow.get("doc_id")).longValue());
        assertEquals("人工复核回流", evalRow.get("source"));
        assertEquals(categoryId, ((Number) evalRow.get("gold_category_id")).longValue());
        assertEquals(0, ((Number) evalRow.get("is_holdout")).intValue());
        assertTrue(String.valueOf(evalRow.get("gold_payload")).contains("周报表"));

        assertEquals("HANDLED", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE id = ?", String.class, reviewId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT handled_at FROM review_queue WHERE id = ?", Object.class, reviewId));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT corrected_category_id FROM review_queue WHERE id = ?", Long.class, reviewId));

        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId));
        BigDecimal confidence = jdbcTemplate.queryForObject(
                "SELECT confidence FROM data_record WHERE id = ?", BigDecimal.class, dataRecordId);
        assertNotNull(confidence);
        assertEquals(0, confidence.compareTo(new BigDecimal("1.0000")));

        Map<String, Object> expRow = jdbcTemplate.queryForMap(
                "SELECT doc_type, failure_pattern, effective_strategy, success_count, fail_count "
                        + "FROM experience_case");
        assertEquals("周报表", expRow.get("doc_type"));
        assertEquals("CLASSIFY_UNCERTAIN", expRow.get("failure_pattern"));
        assertEquals(ruleExpr, expRow.get("effective_strategy"));
        assertEquals(1, ((Number) expRow.get("success_count")).intValue());
        assertEquals(0, ((Number) expRow.get("fail_count")).intValue());

        assertEquals("doc_type", jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(rule_expr, '$.and[0].field')) "
                        + "FROM category WHERE id = ?",
                String.class, categoryId));
        assertEquals("周报表", jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(rule_expr, '$.and[0].value')) "
                        + "FROM category WHERE id = ?",
                String.class, categoryId));
    }

    @Test
    void shouldRejectInvalidHumanPayloadWithoutSideEffects() {
        String traceId = UUID.randomUUID().toString();
        Long categoryId = insertCategory("W4TEST_非法JSON");
        Long documentId = insertDocument(traceId);
        Long dataRecordId = insertDataRecord(documentId, "{\"doc_type\":\"周报表\",\"amount\":100}");
        Long reviewId = insertReview(documentId, dataRecordId, "CLASSIFY_UNCERTAIN", "PENDING");

        assertThrows(IllegalArgumentException.class,
                () -> reviewService.submit(reviewId, "{not-valid-json", categoryId, null));

        assertEquals(0, countAll("eval_dataset"));
        assertEquals(0, countAll("experience_case"));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE id = ?", String.class, reviewId));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId));

        assertThrows(IllegalArgumentException.class,
                () -> reviewService.submit(reviewId, "[]", categoryId, null));
        assertEquals(0, countAll("eval_dataset"));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE id = ?", String.class, reviewId));
    }

    @Test
    void shouldApproveAgentWithoutWritingEvalDataset() {
        String traceId = UUID.randomUUID().toString();
        Long categoryId = insertCategory("W4TEST_采纳");
        Long documentId = insertDocument(traceId);
        Long dataRecordId = insertDataRecord(documentId, "{\"doc_type\":\"周报表\",\"amount\":100}");
        jdbcTemplate.update(
                "UPDATE data_record SET category_id = ? WHERE id = ?", categoryId, dataRecordId);
        Long reviewId = insertReview(documentId, dataRecordId, "CLASSIFY_UNCERTAIN", "PENDING");

        ReviewService.SubmitResult result = reviewService.approveAgent(reviewId);

        assertEquals("APPROVED", result.status());
        assertNull(result.evalDatasetId());
        assertEquals("APPROVED", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE id = ?", String.class, reviewId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT handled_at FROM review_queue WHERE id = ?", Object.class, reviewId));
        assertEquals(0, countAll("eval_dataset"));
        assertEquals(categoryId, jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId));

        assertThrows(IllegalArgumentException.class,
                () -> reviewService.approveAgent(reviewId));
    }

    private Long insertCategory(String name) {
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, ?, 1, NULL, 1)",
                name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = ?", Long.class, name);
    }

    private Long insertDocument(String traceId) {
        jdbcTemplate.update(
                "INSERT INTO import_operation (operator_id, file_name, mime, size_bytes, "
                        + "import_mode, result, trace_id, created_at) "
                        + "VALUES (1, 'review.csv', 'text/csv', 128, 'CLASSIFY_ONLY', "
                        + "'SUCCESS', ?, NOW())",
                traceId);
        jdbcTemplate.update(
                "INSERT INTO document (workspace_id, doc_type, title, status, created_at) "
                        + "VALUES (1, '周报表', 'review.csv', 'PROCESSING', NOW())");
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM document", Long.class);
    }

    private Long insertDataRecord(Long documentId, String payload) {
        jdbcTemplate.update(
                "INSERT INTO data_record (document_id, workspace_id, schema_code, payload, "
                        + "source_type, version, is_latest, created_at) "
                        + "VALUES (?, 1, 'DEFAULT', ?, 'IMPORT_STRUCT', 1, 1, NOW())",
                documentId, payload);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM data_record", Long.class);
    }

    private Long insertReview(
            Long documentId, Long dataRecordId, String reason, String status) {
        jdbcTemplate.update(
                "INSERT INTO review_queue (document_id, data_record_id, reason, status, created_at) "
                        + "VALUES (?, ?, ?, ?, NOW())",
                documentId, dataRecordId, reason, status);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM review_queue", Long.class);
    }

    private int countAll(String table) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
