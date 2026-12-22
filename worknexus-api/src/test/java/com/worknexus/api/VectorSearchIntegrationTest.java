package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.infra.vector.EmbeddingService;
import com.worknexus.infra.vector.VectorStoreService;
import com.worknexus.pipeline.ReviewService;
import com.worknexus.pipeline.agent.AgentTool;
import com.worknexus.pipeline.agent.ToolRegistry;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * W8-2 向量检索集成测试：默认 stub，不连接 Qdrant。
 */
@SpringBootTest(properties = {
        "vector.provider=stub",
        "vector.qdrant-url=http://127.0.0.1:1"
})
class VectorSearchIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private VectorStoreService vectorStoreService;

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
    void searchSimilarDocsReturnsZeroMatchesWithoutQdrant() {
        assertTrue(!vectorStoreService.isQdrantEnabled());
        AgentTool tool = toolRegistry.get("search_similar_docs");
        assertNotNull(tool);

        String result = tool.execute("{\"text\":\"周报表 金额合计校验不一致\"}");

        assertTrue(result.contains("\"matches\":0"), result);
        assertTrue(result.contains("\"items\":[]"), result);
        assertTrue(result.contains("\"status\":\"OK\""), result);
    }

    @Test
    void embeddingIsDeterministicAndSameTextIsMostSimilar() {
        String sameText = "周报表 金额合计校验不一致 AMOUNT_MISMATCH";
        String differentText = "项目验收报告 缺少签字盖章 SIGNATURE_MISSING";

        float[] first = embeddingService.embed(sameText);
        float[] second = embeddingService.embed(sameText);
        float[] different = embeddingService.embed(differentText);

        assertEquals(512, first.length);
        assertEquals(512, second.length);
        assertEquals(512, different.length);

        double selfSimilarity = cosine(first, second);
        double otherSimilarity = cosine(first, different);
        assertTrue(selfSimilarity > otherSimilarity,
                "self=" + selfSimilarity + " other=" + otherSimilarity);
        assertTrue(selfSimilarity > 0.99, "self=" + selfSimilarity);
        assertTrue(otherSimilarity < 0.99, "other=" + otherSimilarity);

        float[] empty = embeddingService.embed("   ");
        assertEquals(512, empty.length);
        for (float value : empty) {
            assertEquals(0.0f, value);
        }
    }

    @Test
    void reviewSubmitWithStubVectorStoreDoesNotThrow() {
        String traceId = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                        + "VALUES (NULL, 'W8VEC_周报', 1, NULL, 1)");
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM category WHERE name = 'W8VEC_周报'", Long.class);
        jdbcTemplate.update(
                "INSERT INTO import_operation (operator_id, file_name, mime, size_bytes, "
                        + "import_mode, result, trace_id, created_at) "
                        + "VALUES (1, 'vector.csv', 'text/csv', 128, 'CLASSIFY_ONLY', "
                        + "'SUCCESS', ?, NOW())",
                traceId);
        jdbcTemplate.update(
                "INSERT INTO document (workspace_id, doc_type, title, status, created_at) "
                        + "VALUES (1, '周报表', 'vector.csv', 'PROCESSING', NOW())");
        Long documentId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM document", Long.class);
        jdbcTemplate.update(
                "INSERT INTO data_record (document_id, workspace_id, schema_code, payload, "
                        + "source_type, version, is_latest, created_at) "
                        + "VALUES (?, 1, 'DEFAULT', ?, 'IMPORT_STRUCT', 1, 1, NOW())",
                documentId, "{\"doc_type\":\"周报表\",\"amount\":100}");
        Long dataRecordId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM data_record", Long.class);
        jdbcTemplate.update(
                "INSERT INTO review_queue (document_id, data_record_id, reason, status, created_at) "
                        + "VALUES (?, ?, 'CLASSIFY_UNCERTAIN', 'PENDING', NOW())",
                documentId, dataRecordId);
        Long reviewId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM review_queue", Long.class);

        ReviewService.SubmitResult result = reviewService.submit(
                reviewId,
                "{\"doc_type\":\"周报表\",\"amount\":200}",
                categoryId,
                "{\"and\":[{\"field\":\"doc_type\",\"op\":\"==\",\"value\":\"周报表\"}]}");

        assertEquals("HANDLED", result.status());
        assertNotNull(result.evalDatasetId());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM experience_case", Integer.class));
    }

    private static double cosine(float[] left, float[] right) {
        double dot = 0.0;
        double leftNorm = 0.0;
        double rightNorm = 0.0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        if (leftNorm == 0.0 || rightNorm == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }
}
