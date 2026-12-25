package com.worknexus.pipeline;

import com.worknexus.domain.event.ClassifiedEvent;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.pipeline.agent.ModelGateway;
import com.worknexus.pipeline.agent.ModelGateway.ClassifyResult;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * 智能分类三级策略：
 * 1. 规则命中（ClassifyStage，basis_type=RULE）；
 * 2. LLM 兜底（ModelGateway.classify，basis_type=MODEL）；
 * 3. 人工确认（写 review_queue，reason=CLASSIFY_UNCERTAIN，不写 archive_record）。
 *
 * <p>命中时写 archive_record、更新 data_record.category_id；每次调用写一条
 * task_step(step_name=CLASSIFY) 并通过 ProgressHub 推进度。
 */
@Service
public class SmartClassifyService {

    private static final int BASIS_REF_MAX_LENGTH = 128;
    private static final String PIPELINE_CODE = "SMART_CLASSIFY";

    private final JdbcTemplate jdbcTemplate;
    private final ParseStage parseStage;
    private final ClassifyStage classifyStage;
    private final ModelGateway modelGateway;
    private final ProgressHub progressHub;
    private final ApplicationEventPublisher eventPublisher;

    public SmartClassifyService(
            JdbcTemplate jdbcTemplate,
            ParseStage parseStage,
            ClassifyStage classifyStage,
            ModelGateway modelGateway,
            ProgressHub progressHub,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.parseStage = parseStage;
        this.classifyStage = classifyStage;
        this.modelGateway = modelGateway;
        this.progressHub = progressHub;
        this.eventPublisher = eventPublisher;
    }

    public SmartClassifyResult classify(Long dataRecordId, String traceId) {
        long startNanos = System.nanoTime();
        ParsedDoc parsed = parseStage.parse(dataRecordId);
        Long taskId = insertProcessTask(dataRecordId, traceId);

        // 第一级：规则命中
        ClassifyStage.Result ruleResult = classifyStage.classify(parsed);
        if (ruleResult.categoryId() != null && ruleResult.confidence() > 0) {
            String ruleExpr = jdbcTemplate.queryForObject(
                    "SELECT rule_expr FROM category WHERE id = ?",
                    String.class, ruleResult.categoryId());
            String basisRef = ruleExpr == null || ruleExpr.isBlank()
                    ? "RULE:category:" + ruleResult.categoryId()
                    : "RULE:matched rule_expr=" + ruleExpr;
            return finishHit(taskId, parsed, ruleResult.categoryId(), "RULE",
                    basisRef, ruleResult.confidence(), startNanos);
        }

        // 第二级：LLM 兜底
        String prompt = buildPrompt(parsed);
        ClassifyResult modelResult = modelGateway.classify(prompt, parsed.getDocType());
        if (modelResult != null && modelResult.categoryId() != null && modelResult.confidence() > 0) {
            String basisRef = "MODEL:LLM " + (modelResult.reason() == null
                    ? "keyword=" + parsed.getDocType()
                    : modelResult.reason());
            return finishHit(taskId, parsed, modelResult.categoryId(), "MODEL",
                    basisRef, modelResult.confidence(), startNanos);
        }

        // 第三级：人工确认
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, dataRecordId);
        jdbcTemplate.update(
                "INSERT INTO review_queue (document_id, data_record_id, reason, status, created_at) "
                        + "VALUES (?, ?, 'CLASSIFY_UNCERTAIN', 'PENDING', NOW())",
                documentId, dataRecordId);
        long durationMs = elapsedMs(startNanos);
        insertTaskStep(taskId, "SUCCESS", "needHuman=true", durationMs);
        jdbcTemplate.update(
                "UPDATE process_task SET status = 'MANUAL_REVIEW', finished_at = NOW() WHERE id = ?",
                taskId);
        progressHub.publish(taskId, "CLASSIFY", 100);
        return new SmartClassifyResult(null, null, 0.0, true);
    }

    private SmartClassifyResult finishHit(
            Long taskId,
            ParsedDoc parsed,
            Long categoryId,
            String basisType,
            String basisRef,
            double confidence,
            long startNanos) {
        DataRecordRef ref = jdbcTemplate.queryForObject(
                "SELECT document_id, workspace_id FROM data_record WHERE id = ?",
                (rs, rowNum) -> new DataRecordRef(
                        rs.getObject("document_id", Long.class),
                        rs.getObject("workspace_id", Long.class)),
                parsed.getDataRecordId());
        if (ref == null) {
            throw new IllegalStateException("data_record not found: " + parsed.getDataRecordId());
        }
        String safeBasisRef = truncate(basisRef, BASIS_REF_MAX_LENGTH);
        jdbcTemplate.update(
                "INSERT INTO archive_record (document_id, data_record_id, category_id, workspace_id, "
                        + "basis_type, basis_ref, confidence, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                ref.documentId(), parsed.getDataRecordId(), categoryId, ref.workspaceId(),
                basisType, safeBasisRef, BigDecimal.valueOf(confidence));
        jdbcTemplate.update(
                "UPDATE data_record SET category_id = ? WHERE id = ?",
                categoryId, parsed.getDataRecordId());
        long durationMs = elapsedMs(startNanos);
        insertTaskStep(taskId, "SUCCESS", basisType + ":" + safeBasisRef, durationMs);
        jdbcTemplate.update(
                "UPDATE process_task SET status = 'DONE', finished_at = NOW() WHERE id = ?",
                taskId);
        progressHub.publish(taskId, "CLASSIFY", 100);
        eventPublisher.publishEvent(new ClassifiedEvent(
                taskId, ref.documentId(), categoryId, basisType, confidence));
        return new SmartClassifyResult(categoryId, basisType, confidence, false);
    }

    private Long insertProcessTask(Long dataRecordId, String traceId) {
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, dataRecordId);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO process_task (document_id, data_record_id, pipeline_code, status, "
                            + "trace_id, started_at) VALUES (?, ?, ?, 'PENDING', ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, documentId);
            ps.setObject(2, dataRecordId);
            ps.setString(3, PIPELINE_CODE);
            ps.setString(4, traceId);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert process_task did not return a generated key");
        }
        return key.longValue();
    }

    private void insertTaskStep(Long taskId, String status, String outputDigest, long durationMs) {
        int durationMsInt = (int) Math.min(Integer.MAX_VALUE, durationMs);
        jdbcTemplate.update(
                "INSERT INTO task_step (task_id, step_name, status, output_digest, duration_ms, created_at) "
                        + "VALUES (?, 'CLASSIFY', ?, ?, ?, NOW())",
                taskId, status, outputDigest, durationMsInt);
    }

    private String buildPrompt(ParsedDoc parsed) {
        String text = parsed.getNormalizedText() == null ? "" : parsed.getNormalizedText();
        return "doc_type=" + parsed.getDocType() + "\n" + text;
    }

    private long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private record DataRecordRef(Long documentId, Long workspaceId) {
    }

    public record SmartClassifyResult(
            Long categoryId, String basisType, double confidence, boolean needHuman) {
    }
}
