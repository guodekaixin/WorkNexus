package com.worknexus.pipeline;

import com.worknexus.domain.event.ReviewCorrectedEvent;
import com.worknexus.infra.vector.VectorStoreService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 人工复核台服务：查询待复核队列、提交人工改判并回流评测集/经验库、采纳 Agent 结果。
 */
@Service
public class ReviewService {

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_HANDLED = "HANDLED";
    private static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    private static final String EVAL_SOURCE_HUMAN_REVIEW = "人工复核回流";

    private final JdbcTemplate jdbcTemplate;
    private final SystemMessageService systemMessageService;
    private final VectorStoreService vectorStoreService;
    private final ApplicationEventPublisher eventPublisher;
    private final tools.jackson.databind.ObjectMapper objectMapper =
            new tools.jackson.databind.ObjectMapper();

    public ReviewService(
            JdbcTemplate jdbcTemplate,
            SystemMessageService systemMessageService,
            VectorStoreService vectorStoreService,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.systemMessageService = systemMessageService;
        this.vectorStoreService = vectorStoreService;
        this.eventPublisher = eventPublisher;
    }

    public List<ReviewItem> listPending(String status) {
        String targetStatus = status == null || status.isBlank() ? STATUS_PENDING : status;
        return jdbcTemplate.query(
                "SELECT id, document_id, data_record_id, reason, status "
                        + "FROM review_queue WHERE status = ? ORDER BY id",
                (rs, rowNum) -> new ReviewItem(
                        rs.getObject("id", Long.class),
                        rs.getObject("document_id", Long.class),
                        rs.getObject("data_record_id", Long.class),
                        rs.getString("reason"),
                        rs.getString("status")),
                targetStatus);
    }

    @Transactional
    public SubmitResult submit(
            Long reviewId,
            String humanPayloadJson,
            Long correctedCategoryId,
            String ruleExpr) {
        ReviewRow review = requireUnhandled(reviewId);

        if (humanPayloadJson == null) {
            throw new IllegalArgumentException("humanPayload must be a JSON object");
        }
        Map<String, Object> parsed = JsonLite.parseObject(humanPayloadJson);
        if (parsed == null) {
            throw new IllegalArgumentException("humanPayload must be a JSON object");
        }

        jdbcTemplate.update(
                "UPDATE review_queue SET status = 'HANDLED', human_payload = ?, "
                        + "corrected_category_id = ?, handled_at = NOW() WHERE id = ?",
                humanPayloadJson, correctedCategoryId, reviewId);

        if (review.dataRecordId() != null) {
            jdbcTemplate.update(
                    "UPDATE data_record SET category_id = ?, confidence = 1.0000 WHERE id = ?",
                    correctedCategoryId, review.dataRecordId());
        }

        Long evalDatasetId = insertEvalDataset(
                review.documentId(), humanPayloadJson, correctedCategoryId);

        ExperienceUpsert experience = upsertExperienceCase(review, humanPayloadJson, ruleExpr);
        indexExperienceCase(reviewId, review, experience);

        boolean hasRule = ruleExpr != null && !ruleExpr.isBlank();
        if (hasRule && correctedCategoryId != null) {
            jdbcTemplate.update(
                    "UPDATE category SET rule_expr = ? WHERE id = ?",
                    ruleExpr, correctedCategoryId);
        }

        systemMessageService.post(
                "REVIEW", reviewId, "复核结果：复核单 " + reviewId + " 已改判为人工结果");
        eventPublisher.publishEvent(
                new ReviewCorrectedEvent(reviewId, review.documentId(), correctedCategoryId));

        return new SubmitResult(STATUS_HANDLED, evalDatasetId);
    }

    @Transactional
    public SubmitResult approveAgent(Long reviewId) {
        requireUnhandled(reviewId);
        jdbcTemplate.update(
                "UPDATE review_queue SET status = 'APPROVED', handled_at = NOW() WHERE id = ?",
                reviewId);
        systemMessageService.post(
                "REVIEW", reviewId, "复核结果：复核单 " + reviewId + " 已批准 Agent 建议");
        return new SubmitResult(STATUS_APPROVED, null);
    }

    @Transactional
    public SubmitResult reject(Long reviewId, String reason) {
        requireUnhandled(reviewId);
        if (reason != null && !reason.isBlank()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rejectReason", reason);
            jdbcTemplate.update(
                    "UPDATE review_queue SET status = ?, human_payload = ?, "
                            + "handled_at = NOW() WHERE id = ?",
                    STATUS_REJECTED, objectMapper.writeValueAsString(payload), reviewId);
        } else {
            jdbcTemplate.update(
                    "UPDATE review_queue SET status = ?, handled_at = NOW() WHERE id = ?",
                    STATUS_REJECTED, reviewId);
        }
        systemMessageService.post(
                "REVIEW", reviewId, "复核结果：复核单 " + reviewId + " 已驳回");
        return new SubmitResult(STATUS_REJECTED, null);
    }

    private ReviewRow requireUnhandled(Long reviewId) {
        if (reviewId == null) {
            throw new IllegalArgumentException("reviewId must not be null");
        }
        List<ReviewRow> rows = jdbcTemplate.query(
                "SELECT id, document_id, data_record_id, reason, status "
                        + "FROM review_queue WHERE id = ?",
                (rs, rowNum) -> new ReviewRow(
                        rs.getObject("id", Long.class),
                        rs.getObject("document_id", Long.class),
                        rs.getObject("data_record_id", Long.class),
                        rs.getString("reason"),
                        rs.getString("status")),
                reviewId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("review_queue row not found: " + reviewId);
        }
        ReviewRow review = rows.get(0);
        if (STATUS_HANDLED.equals(review.status())
                || STATUS_APPROVED.equals(review.status())
                || STATUS_REJECTED.equals(review.status())) {
            throw new IllegalArgumentException(
                    "review_queue row already handled: " + reviewId + " status=" + review.status());
        }
        return review;
    }

    private Long insertEvalDataset(
            Long documentId, String humanPayloadJson, Long correctedCategoryId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO eval_dataset (doc_id, gold_payload, gold_category_id, source, "
                            + "is_holdout) VALUES (?, ?, ?, ?, 0)",
                    Statement.RETURN_GENERATED_KEYS);
            if (documentId == null) {
                ps.setNull(1, Types.BIGINT);
            } else {
                ps.setLong(1, documentId);
            }
            ps.setString(2, humanPayloadJson);
            if (correctedCategoryId == null) {
                ps.setNull(3, Types.BIGINT);
            } else {
                ps.setLong(3, correctedCategoryId);
            }
            ps.setString(4, EVAL_SOURCE_HUMAN_REVIEW);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? null : key.longValue();
    }

    private ExperienceUpsert upsertExperienceCase(
            ReviewRow review, String humanPayloadJson, String ruleExpr) {
        String docType = null;
        if (review.dataRecordId() != null) {
            List<String> types = jdbcTemplate.query(
                    "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.doc_type')) "
                            + "FROM data_record WHERE id = ?",
                    (rs, rowNum) -> rs.getString(1),
                    review.dataRecordId());
            if (!types.isEmpty()) {
                docType = types.get(0);
            }
        }
        String failurePattern = review.reason();
        String effectiveStrategy = ruleExpr != null && !ruleExpr.isBlank()
                ? ruleExpr
                : humanPayloadJson;

        List<Long> existingIds = jdbcTemplate.query(
                "SELECT id FROM experience_case WHERE doc_type <=> ? AND failure_pattern <=> ? "
                        + "ORDER BY id LIMIT 1",
                (rs, rowNum) -> rs.getObject("id", Long.class),
                docType, failurePattern);
        if (!existingIds.isEmpty()) {
            jdbcTemplate.update(
                    "UPDATE experience_case SET success_count = success_count + 1, "
                            + "effective_strategy = ?, updated_at = NOW() WHERE id = ?",
                    effectiveStrategy, existingIds.get(0));
        } else {
            jdbcTemplate.update(
                    "INSERT INTO experience_case (doc_type, failure_pattern, effective_strategy, "
                            + "success_count, fail_count, updated_at) "
                            + "VALUES (?, ?, ?, 1, 0, NOW())",
                    docType, failurePattern, effectiveStrategy);
        }
        return new ExperienceUpsert(docType, failurePattern, effectiveStrategy);
    }

    private void indexExperienceCase(Long reviewId, ReviewRow review, ExperienceUpsert experience) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("docType", experience.docType());
        payload.put("documentId", review.documentId());
        payload.put("dataRecordId", review.dataRecordId());
        payload.put("failurePattern", experience.failurePattern());
        payload.put("strategy", experience.effectiveStrategy());
        payload.put("source", "experience_case");
        String text = experience.docType() + " " + experience.failurePattern()
                + " " + experience.effectiveStrategy();
        vectorStoreService.upsert("experience:" + reviewId, text, payload);
    }

    private record ExperienceUpsert(String docType, String failurePattern, String effectiveStrategy) {
    }

    private record ReviewRow(
            Long id, Long documentId, Long dataRecordId, String reason, String status) {
    }

    public record ReviewItem(
            Long id, Long documentId, Long dataRecordId, String reason, String status) {
    }

    public record SubmitResult(String status, Long evalDatasetId) {
    }
}
