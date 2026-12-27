package com.worknexus.api.pipeline;

import com.worknexus.api.common.ApiConflictException;
import com.worknexus.api.common.ApiNotFoundException;
import com.worknexus.common.TraceContext;
import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.ocr.OcrConfig;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.infra.vector.VectorConfig;
import com.worknexus.pipeline.ArchiveStage;
import com.worknexus.pipeline.CheckpointRepository;
import com.worknexus.pipeline.ClassifyStage;
import com.worknexus.pipeline.ParseStage;
import com.worknexus.pipeline.PipelineCheckpoint;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.ProgressHub;
import com.worknexus.pipeline.ReconstructStage;
import com.worknexus.pipeline.SnapshotService;
import com.worknexus.pipeline.ValidateStage;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 流水线 REST 入口：POST /api/pipeline/full 同步执行完整流水线；
 * GET /api/pipeline/tasks/{taskId}/progress 订阅 SSE 进度；
 * F6.1 断点续跑：POST /api/pipeline/tasks/{taskId}/resume、GET checkpoint 与任务列表。
 */
@RestController
@RequestMapping("/api/pipeline")
@Import({
        PipelineOrchestrator.class,
        SystemMessageService.class,
        ConversationService.class,
        FileAssetService.class,
        ProgressHub.class,
        ParseStage.class,
        ReconstructStage.class,
        ValidateStage.class,
        ClassifyStage.class,
        ArchiveStage.class,
        SnapshotService.class,
        CheckpointRepository.class,
        StorageConfig.class,
        OcrConfig.class,
        VectorConfig.class
})
public class PipelineController {

    private static final List<String> FULL_STEPS = List.of(
            PipelineOrchestrator.STEP_PARSE,
            PipelineOrchestrator.STEP_RECONSTRUCT,
            PipelineOrchestrator.STEP_VALIDATE,
            PipelineOrchestrator.STEP_CLASSIFY,
            PipelineOrchestrator.STEP_ARCHIVE);
    private static final int MAX_TASK_LIST_LIMIT = 200;

    private final PipelineOrchestrator pipelineOrchestrator;
    private final ProgressHub progressHub;
    private final CheckpointRepository checkpointRepository;
    private final JdbcTemplate jdbcTemplate;

    public PipelineController(
            PipelineOrchestrator pipelineOrchestrator,
            ProgressHub progressHub,
            CheckpointRepository checkpointRepository,
            JdbcTemplate jdbcTemplate) {
        this.pipelineOrchestrator = pipelineOrchestrator;
        this.progressHub = progressHub;
        this.checkpointRepository = checkpointRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping(value = "/tasks/{taskId}/progress", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter progress(@PathVariable Long taskId) {
        return progressHub.subscribe(taskId);
    }

    @PostMapping("/full")
    public Map<String, Long> runFull(@RequestBody FullPipelineRequest request) {
        String traceId = request.traceId();
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContext.current();
        }
        Long taskId = pipelineOrchestrator.runFullPipeline(request.dataRecordId(), traceId);
        return Map.of("taskId", taskId);
    }

    @PostMapping("/tasks/{taskId}/resume")
    public Map<String, Object> resume(@PathVariable Long taskId) {
        try {
            pipelineOrchestrator.resumePipeline(taskId);
        } catch (PipelineOrchestrator.PipelineTaskNotFoundException ex) {
            throw new ApiNotFoundException(ex.getMessage());
        } catch (PipelineOrchestrator.PipelineTaskConflictException ex) {
            throw new ApiConflictException(ex.getMessage());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", taskId);
        body.put("status", requireStatus(taskId));
        body.put("completedSteps", completedSteps(taskId));
        return body;
    }

    @GetMapping("/tasks/{taskId}/checkpoint")
    public Map<String, Object> checkpoint(@PathVariable Long taskId) {
        String status = findStatus(taskId);
        if (status == null) {
            throw new ApiNotFoundException("处理任务不存在: " + taskId);
        }
        List<String> completed = completedSteps(taskId);
        List<String> pending = FULL_STEPS.stream()
                .filter(step -> !completed.contains(step))
                .toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", taskId);
        body.put("status", status);
        body.put("completedSteps", completed);
        body.put("pendingSteps", pending);
        return body;
    }

    @GetMapping("/tasks")
    public Map<String, Object> listTasks(
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        int effectiveLimit = Math.max(1, Math.min(limit, MAX_TASK_LIST_LIMIT));
        List<TaskListRow> rows = jdbcTemplate.query(
                "SELECT id, document_id, data_record_id, status, trace_id, started_at, finished_at "
                        + "FROM process_task ORDER BY id DESC LIMIT ?",
                (rs, rowNum) -> new TaskListRow(
                        rs.getLong("id"),
                        rs.getObject("document_id", Long.class),
                        rs.getObject("data_record_id", Long.class),
                        rs.getString("status"),
                        rs.getString("trace_id"),
                        toLocalDateTime(rs.getTimestamp("started_at")),
                        toLocalDateTime(rs.getTimestamp("finished_at"))),
                effectiveLimit);
        List<Map<String, Object>> items = rows.stream().map(row -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskId", row.taskId());
            item.put("documentId", row.documentId());
            item.put("dataRecordId", row.dataRecordId());
            item.put("status", row.status());
            item.put("traceId", row.traceId());
            item.put("startedAt", row.startedAt());
            item.put("finishedAt", row.finishedAt());
            item.put("completedSteps", completedSteps(row.taskId()));
            return item;
        }).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        return body;
    }

    private String findStatus(Long taskId) {
        List<String> statuses = jdbcTemplate.query(
                "SELECT status FROM process_task WHERE id = ?",
                (rs, rowNum) -> rs.getString("status"),
                taskId);
        return statuses.isEmpty() ? null : statuses.get(0);
    }

    private String requireStatus(Long taskId) {
        String status = findStatus(taskId);
        if (status == null) {
            throw new ApiNotFoundException("处理任务不存在: " + taskId);
        }
        return status;
    }

    private List<String> completedSteps(Long taskId) {
        PipelineCheckpoint checkpoint = checkpointRepository.load(taskId);
        return checkpoint == null ? List.of() : checkpoint.completedSteps();
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    public record FullPipelineRequest(Long dataRecordId, String traceId) {
    }

    private record TaskListRow(
            Long taskId,
            Long documentId,
            Long dataRecordId,
            String status,
            String traceId,
            LocalDateTime startedAt,
            LocalDateTime finishedAt) {
    }
}
