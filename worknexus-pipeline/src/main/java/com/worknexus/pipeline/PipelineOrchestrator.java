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
import java.util.List;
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
 *
 * <p>每步 SUCCESS 后把输出写入 pipeline_checkpoint，任务中断后可通过 resumePipeline
 * 跳过已完成阶段继续执行，不重复调用 Stage、不重复归档、不重复发布领域事件。
 */
@Service
public class PipelineOrchestrator {

    public static final String STEP_PARSE = "PARSE";
    public static final String STEP_RECONSTRUCT = "RECONSTRUCT";
    public static final String STEP_VALIDATE = "VALIDATE";
    public static final String STEP_CLASSIFY = "CLASSIFY";
    public static final String STEP_ARCHIVE = "ARCHIVE";

    private static final String OPERATOR_SYSTEM = "SYSTEM";
    private static final String OPERATOR_MANUAL_REVIEW = "system";
    private static final int MAX_VALIDATE_RETRIES = 2;
    private static final List<TaskStatus> MAIN_CHAIN = List.of(
            TaskStatus.PENDING,
            TaskStatus.PARSING,
            TaskStatus.AGENT_RECONSTRUCTING,
            TaskStatus.VALIDATING,
            TaskStatus.CLASSIFYING,
            TaskStatus.ARCHIVED,
            TaskStatus.DONE);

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
    private final CheckpointRepository checkpointRepository;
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
            ApplicationEventPublisher eventPublisher,
            CheckpointRepository checkpointRepository) {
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
        this.checkpointRepository = checkpointRepository;
    }

    public Long runFullPipeline(Long dataRecordId, String traceId) {
        Long taskId = insertProcessTask(dataRecordId, traceId);
        PipelineCheckpoint checkpoint = PipelineCheckpoint.empty(dataRecordId, traceId);
        checkpointRepository.save(taskId, checkpoint);
        execute(taskId, checkpoint);
        return taskId;
    }

    public Long resumePipeline(Long taskId) {
        List<TaskRow> rows = jdbcTemplate.query(
                "SELECT data_record_id, trace_id, status FROM process_task "
                        + "WHERE id = ? AND pipeline_code = ?",
                (rs, rowNum) -> new TaskRow(
                        rs.getObject("data_record_id", Long.class),
                        rs.getString("trace_id"),
                        rs.getString("status")),
                taskId,
                PipelineCode.FULL_PIPELINE.name());
        if (rows.isEmpty()) {
            throw new PipelineTaskNotFoundException("处理任务不存在: " + taskId);
        }
        TaskRow row = rows.get(0);
        TaskStatus status = TaskStatus.valueOf(row.status());
        if (status == TaskStatus.DONE
                || status == TaskStatus.FAILED
                || status == TaskStatus.MANUAL_REVIEW) {
            throw new PipelineTaskConflictException("任务状态不允许续跑: " + status);
        }
        PipelineCheckpoint checkpoint = checkpointRepository.load(taskId);
        if (checkpoint == null) {
            checkpoint = PipelineCheckpoint.empty(row.dataRecordId(), row.traceId());
        }
        execute(taskId, checkpoint);
        return taskId;
    }

    /**
     * 执行（或续跑）FULL_PIPELINE：completedSteps 已含的步骤直接复用快照输出，
     * 未完成的步骤按 PARSE -> RECONSTRUCT -> VALIDATE -> CLASSIFY -> ARCHIVE 顺序执行。
     */
    private void execute(Long taskId, PipelineCheckpoint checkpoint) {
        Long dataRecordId = checkpoint.dataRecordId();
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM data_record WHERE id = ?", Long.class, dataRecordId);

        ParsedDoc parsed;
        if (checkpoint.hasStep(STEP_PARSE)) {
            parsed = checkpoint.toParsedDoc();
        } else {
            transition(taskId, TaskStatus.PARSING);
            ParsedDoc parsedResult = runStep(
                    taskId, STEP_PARSE, 20, () -> parseStage.parse(dataRecordId));
            checkpoint = checkpoint.withParsed(parsedResult).withStep(STEP_PARSE);
            checkpointRepository.save(taskId, checkpoint);
            parsed = parsedResult;
        }

        String reconstructed;
        if (checkpoint.hasStep(STEP_RECONSTRUCT)) {
            reconstructed = checkpoint.reconstructedText();
        } else {
            transition(taskId, TaskStatus.AGENT_RECONSTRUCTING);
            String reconstructedResult = runStep(
                    taskId, STEP_RECONSTRUCT, 40, () -> reconstructStage.reconstruct(parsed, taskId));
            checkpoint = checkpoint.withReconstructed(reconstructedResult).withStep(STEP_RECONSTRUCT);
            checkpointRepository.save(taskId, checkpoint);
            eventPublisher.publishEvent(new ReconstructFinishedEvent(taskId, documentId));
            reconstructed = reconstructedResult;
        }

        ValidateResult validateResult;
        if (checkpoint.hasStep(STEP_VALIDATE)) {
            validateResult = checkpoint.toValidateResult();
        } else {
            transition(taskId, TaskStatus.VALIDATING);
            ValidateResult validated = runStep(
                    taskId, STEP_VALIDATE, 60, () -> validateStage.validate(parsed, reconstructed));
            checkpoint = checkpoint
                    .withValidate(validated, checkpoint.validateRetries())
                    .withStep(STEP_VALIDATE);
            checkpointRepository.save(taskId, checkpoint);
            validateResult = validated;
        }
        int retries = checkpoint.validateRetries();
        while (!validateResult.isValid() && retries < MAX_VALIDATE_RETRIES) {
            retries++;
            transition(taskId, TaskStatus.AGENT_RECONSTRUCTING);
            AgentRunResult retryResult = agentRuntime.execute(
                    parsed, TriggerReason.EXCEPTION, validateResult.getIssues(), taskId);
            transition(taskId, TaskStatus.VALIDATING);
            String retryReconstructed = retryResult.reconstructedText();
            validateResult = validateStage.validate(parsed, retryReconstructed);
            checkpoint = checkpoint
                    .withReconstructed(retryReconstructed)
                    .withValidate(validateResult, retries);
            checkpointRepository.save(taskId, checkpoint);
        }
        if (!validateResult.isValid()) {
            moveToManualReview(taskId, dataRecordId);
            return;
        }

        ClassifyStage.Result classification;
        if (checkpoint.hasStep(STEP_CLASSIFY)) {
            classification = checkpoint.toClassification();
        } else {
            transition(taskId, TaskStatus.CLASSIFYING);
            ClassifyStage.Result classified = runStep(
                    taskId, STEP_CLASSIFY, 80, () -> classifyStage.classify(parsed));
            checkpoint = checkpoint.withClassification(classified).withStep(STEP_CLASSIFY);
            checkpointRepository.save(taskId, checkpoint);
            eventPublisher.publishEvent(new ClassifiedEvent(
                    taskId, documentId, classified.categoryId(), "RULE", classified.confidence()));
            classification = classified;
        }

        if (!checkpoint.hasStep(STEP_ARCHIVE)) {
            transition(taskId, TaskStatus.ARCHIVED);
            Integer archived = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM archive_record WHERE data_record_id = ?",
                    Integer.class, dataRecordId);
            if (archived == null || archived == 0) {
                runStep(taskId, STEP_ARCHIVE, 100, () -> archiveStage.archive(parsed, classification));
            }
            checkpoint = checkpoint.withStep(STEP_ARCHIVE);
            checkpointRepository.save(taskId, checkpoint);
        }

        transition(taskId, TaskStatus.DONE);
        jdbcTemplate.update("UPDATE process_task SET finished_at = NOW() WHERE id = ?", taskId);
        systemMessageService.post(
                "TASK", taskId, "重构完成：任务 " + taskId + " 已归档，流水线 DONE");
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

    /**
     * 幂等状态迁移：当前状态等于目标状态直接跳过；当前状态落后多于一步时，
     * 沿主干合法边逐步推进，避免 IllegalTransitionException；其余按单步迁移校验。
     */
    private void transition(Long taskId, TaskStatus next, String operator) {
        String currentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId);
        TaskStatus current = TaskStatus.valueOf(currentStatus);
        if (current == next) {
            return;
        }
        ProcessTask task = new ProcessTask(taskId, PipelineCode.FULL_PIPELINE, current);
        int fromIndex = MAIN_CHAIN.indexOf(current);
        int toIndex = MAIN_CHAIN.indexOf(next);
        if (fromIndex >= 0 && toIndex > fromIndex) {
            for (int i = fromIndex + 1; i <= toIndex; i++) {
                stateMachine.transition(task, MAIN_CHAIN.get(i), operator);
            }
        } else {
            stateMachine.transition(task, next, operator);
        }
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

    /** 续跑目标任务不存在（由 PipelineController 映射为 404 40403）。 */
    public static class PipelineTaskNotFoundException extends RuntimeException {

        public PipelineTaskNotFoundException(String message) {
            super(message);
        }
    }

    /** 续跑目标任务状态冲突（由 PipelineController 映射为 409 40902）。 */
    public static class PipelineTaskConflictException extends RuntimeException {

        public PipelineTaskConflictException(String message) {
            super(message);
        }
    }

    private record TaskRow(Long dataRecordId, String traceId, String status) {
    }
}
