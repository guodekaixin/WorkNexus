package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.domain.state.ProcessTask;
import com.worknexus.domain.state.TaskStateMachine;
import com.worknexus.domain.state.TaskStatus;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * CLASSIFY_ONLY 链路编排：PENDING -> PARSING -> CLASSIFYING -> ARCHIVED -> DONE，
 * 每步写 task_step（PARSE/CLASSIFY/ARCHIVE）并通过 ProgressHub 推送进度。
 */
@Service
public class ClassifyOnlyService {

    private static final String OPERATOR_SYSTEM = "SYSTEM";

    private final JdbcTemplate jdbcTemplate;
    private final ParseStage parseStage;
    private final CategoryQueryTool categoryQueryTool;
    private final ProgressHub progressHub;
    private final TaskStateMachine stateMachine = new TaskStateMachine();

    public ClassifyOnlyService(
            JdbcTemplate jdbcTemplate,
            ParseStage parseStage,
            CategoryQueryTool categoryQueryTool,
            ProgressHub progressHub) {
        this.jdbcTemplate = jdbcTemplate;
        this.parseStage = parseStage;
        this.categoryQueryTool = categoryQueryTool;
        this.progressHub = progressHub;
    }

    public Long runClassifyOnly(Long dataRecordId, String traceId) {
        Long taskId = insertProcessTask(dataRecordId, traceId);

        transition(taskId, TaskStatus.PARSING);
        ParsedDoc parsed = runStep(taskId, "PARSE", 34, () -> parseStage.parse(dataRecordId));

        transition(taskId, TaskStatus.CLASSIFYING);
        Classification classification = runStep(taskId, "CLASSIFY", 67, () -> classify(parsed));

        transition(taskId, TaskStatus.ARCHIVED);
        runStep(taskId, "ARCHIVE", 100, () -> archive(parsed, classification));

        transition(taskId, TaskStatus.DONE);
        jdbcTemplate.update("UPDATE process_task SET finished_at = NOW() WHERE id = ?", taskId);
        return taskId;
    }

    private Long insertProcessTask(Long dataRecordId, String traceId) {
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, dataRecordId);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO process_task (document_id, data_record_id, pipeline_code, status, "
                            + "trace_id, started_at) VALUES (?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, documentId);
            ps.setObject(2, dataRecordId);
            ps.setString(3, PipelineCode.CLASSIFY_ONLY.name());
            ps.setString(4, TaskStatus.PENDING.name());
            ps.setString(5, traceId);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert process_task did not return a generated key");
        }
        return key.longValue();
    }

    private Classification classify(ParsedDoc parsedDoc) {
        List<Long> candidates = categoryQueryTool.query(parsedDoc);
        if (candidates.isEmpty()) {
            return new Classification(null, null, 0.0);
        }
        // RuleCategoryQueryTool 已按 sort 升序返回，取首个即 sort 最小的候选。
        Long categoryId = candidates.get(0);
        String ruleExpr = jdbcTemplate.queryForObject(
                "SELECT rule_expr FROM category WHERE id = ?", String.class, categoryId);
        return new Classification(categoryId, ruleExpr, 1.0);
    }

    private Long archive(ParsedDoc parsedDoc, Classification classification) {
        DataRecordRef ref = jdbcTemplate.queryForObject(
                "SELECT document_id, workspace_id FROM data_record WHERE id = ?",
                (rs, rowNum) -> new DataRecordRef(
                        rs.getObject("document_id", Long.class),
                        rs.getObject("workspace_id", Long.class)),
                parsedDoc.getDataRecordId());
        if (ref == null) {
            throw new IllegalStateException("data_record not found: " + parsedDoc.getDataRecordId());
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO archive_record (document_id, data_record_id, category_id, workspace_id, "
                            + "basis_type, basis_ref, confidence, created_at) "
                            + "VALUES (?, ?, ?, ?, 'RULE', ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, ref.documentId());
            ps.setObject(2, parsedDoc.getDataRecordId());
            ps.setObject(3, classification.categoryId());
            ps.setObject(4, ref.workspaceId());
            ps.setString(5, classification.basisRef());
            ps.setBigDecimal(6, BigDecimal.valueOf(classification.confidence()));
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert archive_record did not return a generated key");
        }
        jdbcTemplate.update(
                "UPDATE data_record SET category_id = ? WHERE id = ?",
                classification.categoryId(), parsedDoc.getDataRecordId());
        return key.longValue();
    }

    private void transition(Long taskId, TaskStatus next) {
        String currentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId);
        ProcessTask task = new ProcessTask(
                taskId, PipelineCode.CLASSIFY_ONLY, TaskStatus.valueOf(currentStatus));
        stateMachine.transition(task, next, OPERATOR_SYSTEM);
        jdbcTemplate.update(
                "UPDATE process_task SET status = ? WHERE id = ?", task.getStatus().name(), taskId);
    }

    private <T> T runStep(Long taskId, String stepName, int pct, Supplier<T> action) {
        long startNanos = System.nanoTime();
        T result = action.get();
        long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        int durationMsInt = (int) Math.min(Integer.MAX_VALUE, durationMs);
        jdbcTemplate.update(
                "INSERT INTO task_step (task_id, step_name, status, duration_ms, created_at) "
                        + "VALUES (?, ?, 'SUCCESS', ?, NOW())",
                taskId, stepName, durationMsInt);
        progressHub.publish(taskId, stepName, pct);
        return result;
    }

    private record Classification(Long categoryId, String basisRef, double confidence) {
    }

    private record DataRecordRef(Long documentId, Long workspaceId) {
    }
}
