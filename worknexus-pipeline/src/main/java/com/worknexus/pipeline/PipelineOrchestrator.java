package com.worknexus.pipeline;

import com.worknexus.domain.agent.TriggerReason;
import com.worknexus.domain.event.ClassifiedEvent;
import com.worknexus.domain.event.ReconstructFinishedEvent;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.pipeline.ValidateResult;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.domain.state.ProcessTask;
import com.worknexus.domain.state.TaskStateMachine;
import com.worknexus.domain.state.TaskStatus;
import com.worknexus.pipeline.agent.AgentRunResult;
import com.worknexus.pipeline.agent.AgentRuntime;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * FULL_PIPELINE 主干编排：PENDING -> PARSING -> AGENT_RECONSTRUCTING -> VALIDATING
 * -> CLASSIFYING -> ARCHIVED -> DONE，每步写 task_step 并通过 ProgressHub 推送进度。
 * VALIDATE 失败时以 EXCEPTION 触发 Agent 重跑重构，最多重试 2 次，仍失败转人工复核。
 */
@Service
public class PipelineOrchestrator {

    private static final String OPERATOR_SYSTEM = "SYSTEM";
    private static final String OPERATOR_MANUAL_REVIEW = "system";
    private static final int MAX_VALIDATE_RETRIES = 2;

    private final JdbcTemplate jdbcTemplate;
    private final ParseStage parseStage;
    private final ReconstructStage reconstructStage;
    private final ValidateStage validateStage;
    private final ClassifyStage classifyStage;
    private final ArchiveStage archiveStage;
    private final ProgressHub progressHub;
    private final AgentRuntime agentRuntime;
    private final SnapshotService snapshotService;
    private final SystemMessageService systemMessageService;
    private final ApplicationEventPublisher eventPublisher;
    private final TaskStateMachine stateMachine = new TaskStateMachine();

    public PipelineOrchestrator(
            JdbcTemplate jdbcTemplate,
            ParseStage parseStage,
            ReconstructStage reconstructStage,
            ValidateStage validateStage,
            ClassifyStage classifyStage,
            ArchiveStage archiveStage,
            ProgressHub progressHub,
            AgentRuntime agentRuntime,
            SnapshotService snapshotService,
            SystemMessageService systemMessageService,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.parseStage = parseStage;
        this.reconstructStage = reconstructStage;
        this.validateStage = validateStage;
        this.classifyStage = classifyStage;
        this.archiveStage = archiveStage;
        this.progressHub = progressHub;
        this.agentRuntime = agentRuntime;
        this.snapshotService = snapshotService;
        this.systemMessageService = systemMessageService;
        this.eventPublisher = eventPublisher;
    }

    public Long runFullPipeline(Long dataRecordId, String traceId) {
        Long taskId = insertProcessTask(dataRecordId, traceId);
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, dataRecordId);

        transition(taskId, TaskStatus.PARSING);
        ParsedDoc parsed = runStep(taskId, "PARSE", 20, () -> parseStage.parse(dataRecordId));

        transition(taskId, TaskStatus.AGENT_RECONSTRUCTING);
        String reconstructed = runStep(
                taskId, "RECONSTRUCT", 40, () -> reconstructStage.reconstruct(parsed, taskId));
        eventPublisher.publishEvent(new ReconstructFinishedEvent(taskId, documentId));

        transition(taskId, TaskStatus.VALIDATING);
        ValidateResult validateResult = runStep(
                taskId, "VALIDATE", 60, () -> validateStage.validate(parsed, reconstructed));
        int retries = 0;
        while (!validateResult.isValid() && retries < MAX_VALIDATE_RETRIES) {
            retries++;
            transition(taskId, TaskStatus.AGENT_RECONSTRUCTING);
            AgentRunResult retryResult = agentRuntime.execute(
                    parsed, TriggerReason.EXCEPTION, validateResult.getIssues(), taskId);
            transition(taskId, TaskStatus.VALIDATING);
            String retryReconstructed = retryResult.reconstructedText();
            validateResult = validateStage.validate(parsed, retryReconstructed);
        }
        if (!validateResult.isValid()) {
            moveToManualReview(taskId, dataRecordId);
            return taskId;
        }

        transition(taskId, TaskStatus.CLASSIFYING);
        ClassifyStage.Result classification = runStep(
                taskId, "CLASSIFY", 80, () -> classifyStage.classify(parsed));
        eventPublisher.publishEvent(new ClassifiedEvent(
                taskId, documentId, classification.categoryId(), "RULE", classification.confidence()));

        transition(taskId, TaskStatus.ARCHIVED);
        runStep(taskId, "ARCHIVE", 100, () -> archiveStage.archive(parsed, classification));

        transition(taskId, TaskStatus.DONE);
        jdbcTemplate.update("UPDATE process_task SET finished_at = NOW() WHERE id = ?", taskId);
        systemMessageService.post(
                "TASK", taskId, "重构完成：任务 " + taskId + " 已归档，流水线 DONE");
        return taskId;
    }

    private void moveToManualReview(Long taskId, Long dataRecordId) {
        transition(taskId, TaskStatus.MANUAL_REVIEW, OPERATOR_MANUAL_REVIEW);
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, dataRecordId);
        jdbcTemplate.update(
                "INSERT INTO review_queue (document_id, data_record_id, reason, status, created_at) "
                        + "VALUES (?, ?, 'AGENT_FAIL', 'PENDING', NOW())",
                documentId, dataRecordId);
        jdbcTemplate.update(
                "UPDATE process_task SET status = ?, finished_at = NOW() WHERE id = ?",
                TaskStatus.MANUAL_REVIEW.name(), taskId);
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
            ps.setString(3, PipelineCode.FULL_PIPELINE.name());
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

    private void transition(Long taskId, TaskStatus next) {
        transition(taskId, next, OPERATOR_SYSTEM);
    }

    private void transition(Long taskId, TaskStatus next, String operator) {
        String currentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId);
        ProcessTask task = new ProcessTask(
                taskId, PipelineCode.FULL_PIPELINE, TaskStatus.valueOf(currentStatus));
        stateMachine.transition(task, next, operator);
        jdbcTemplate.update(
                "UPDATE process_task SET status = ? WHERE id = ?", task.getStatus().name(), taskId);
    }

    private <T> T runStep(Long taskId, String stepName, int pct, Supplier<T> action) {
        long startNanos = System.nanoTime();
        try {
            T result = action.get();
            String snapshotKey = null;
            try {
                snapshotKey = snapshotService.writeStepSnapshot(taskId, stepName, result);
            } catch (RuntimeException ignored) {
                // 快照写入失败不能导致步骤本身失败
            }
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            int durationMsInt = (int) Math.min(Integer.MAX_VALUE, durationMs);
            jdbcTemplate.update(
                    "INSERT INTO task_step (task_id, step_name, status, duration_ms, snapshot_key, "
                            + "created_at) VALUES (?, ?, 'SUCCESS', ?, ?, NOW())",
                    taskId, stepName, durationMsInt, snapshotKey);
            progressHub.publish(taskId, stepName, pct);
            return result;
        } catch (RuntimeException ex) {
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            int durationMsInt = (int) Math.min(Integer.MAX_VALUE, durationMs);
            String snapshotKey = null;
            try {
                snapshotKey = snapshotService.writeFailureSnapshot(
                        taskId, stepName, ex.getMessage());
            } catch (RuntimeException ignored) {
                // 快照写入失败不能掩盖步骤原始异常
            }
            jdbcTemplate.update(
                    "INSERT INTO task_step (task_id, step_name, status, duration_ms, snapshot_key, "
                            + "created_at) VALUES (?, ?, 'FAILED', ?, ?, NOW())",
                    taskId, stepName, durationMsInt, snapshotKey);
            throw ex;
        }
    }
}
