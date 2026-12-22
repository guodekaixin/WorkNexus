package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.pipeline.ValidateResult;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.domain.state.ProcessTask;
import com.worknexus.domain.state.TaskStateMachine;
import com.worknexus.domain.state.TaskStatus;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * FULL_PIPELINE 主干编排：PENDING -> PARSING -> AGENT_RECONSTRUCTING -> VALIDATING
 * -> CLASSIFYING -> ARCHIVED -> DONE，每步写 task_step 并通过 ProgressHub 推送进度。
 */
@Service
public class PipelineOrchestrator {

    private static final String OPERATOR_SYSTEM = "SYSTEM";

    private final JdbcTemplate jdbcTemplate;
    private final ParseStage parseStage;
    private final ReconstructStage reconstructStage;
    private final ValidateStage validateStage;
    private final ClassifyStage classifyStage;
    private final ArchiveStage archiveStage;
    private final ProgressHub progressHub;
    private final TaskStateMachine stateMachine = new TaskStateMachine();

    public PipelineOrchestrator(
            JdbcTemplate jdbcTemplate,
            ParseStage parseStage,
            ReconstructStage reconstructStage,
            ValidateStage validateStage,
            ClassifyStage classifyStage,
            ArchiveStage archiveStage,
            ProgressHub progressHub) {
        this.jdbcTemplate = jdbcTemplate;
        this.parseStage = parseStage;
        this.reconstructStage = reconstructStage;
        this.validateStage = validateStage;
        this.classifyStage = classifyStage;
        this.archiveStage = archiveStage;
        this.progressHub = progressHub;
    }

    public Long runFullPipeline(Long dataRecordId, String traceId) {
        Long taskId = insertProcessTask(dataRecordId, traceId);

        transition(taskId, TaskStatus.PARSING);
        ParsedDoc parsed = runStep(taskId, "PARSE", 20, () -> parseStage.parse(dataRecordId));

        transition(taskId, TaskStatus.AGENT_RECONSTRUCTING);
        String reconstructed = runStep(
                taskId, "RECONSTRUCT", 40, () -> reconstructStage.reconstruct(parsed, taskId));

        transition(taskId, TaskStatus.VALIDATING);
        ValidateResult validateResult = runStep(
                taskId, "VALIDATE", 60, () -> validateStage.validate(parsed, reconstructed));
        if (!validateResult.isValid()) {
            throw new IllegalStateException("validation failed: " + validateResult.getErrors());
        }

        transition(taskId, TaskStatus.CLASSIFYING);
        ClassifyStage.Result classification = runStep(
                taskId, "CLASSIFY", 80, () -> classifyStage.classify(parsed));

        transition(taskId, TaskStatus.ARCHIVED);
        runStep(taskId, "ARCHIVE", 100, () -> archiveStage.archive(parsed, classification));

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
        String currentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId);
        ProcessTask task = new ProcessTask(
                taskId, PipelineCode.FULL_PIPELINE, TaskStatus.valueOf(currentStatus));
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
}
