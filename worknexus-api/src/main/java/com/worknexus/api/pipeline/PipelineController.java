package com.worknexus.api.pipeline;

import com.worknexus.common.TraceContext;
import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.infra.vector.VectorConfig;
import com.worknexus.pipeline.ArchiveStage;
import com.worknexus.pipeline.ClassifyStage;
import com.worknexus.pipeline.ParseStage;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.ProgressHub;
import com.worknexus.pipeline.ReconstructStage;
import com.worknexus.pipeline.SnapshotService;
import com.worknexus.pipeline.ValidateStage;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 流水线 REST 入口：POST /api/pipeline/full 同步执行完整流水线；
 * GET /api/pipeline/tasks/{taskId}/progress 订阅 SSE 进度。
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
        StorageConfig.class,
        VectorConfig.class
})
public class PipelineController {

    private final PipelineOrchestrator pipelineOrchestrator;
    private final ProgressHub progressHub;

    public PipelineController(PipelineOrchestrator pipelineOrchestrator, ProgressHub progressHub) {
        this.pipelineOrchestrator = pipelineOrchestrator;
        this.progressHub = progressHub;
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

    public record FullPipelineRequest(Long dataRecordId, String traceId) {
    }
}
