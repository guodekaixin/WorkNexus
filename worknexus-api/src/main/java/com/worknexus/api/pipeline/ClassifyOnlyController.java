package com.worknexus.api.pipeline;

import com.worknexus.common.TraceContext;
import com.worknexus.infra.ocr.OcrConfig;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.pipeline.ClassifyOnlyService;
import com.worknexus.pipeline.ParseStage;
import com.worknexus.pipeline.ProgressHub;
import com.worknexus.pipeline.RuleCategoryQueryTool;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * CLASSIFY_ONLY REST 入口：POST /api/pipeline/classify-only。
 */
@RestController
@RequestMapping("/api/pipeline")
@Import({
        ClassifyOnlyService.class,
        RuleCategoryQueryTool.class,
        ParseStage.class,
        ProgressHub.class,
        StorageConfig.class,
        OcrConfig.class
})
public class ClassifyOnlyController {

    private final ClassifyOnlyService classifyOnlyService;

    public ClassifyOnlyController(ClassifyOnlyService classifyOnlyService) {
        this.classifyOnlyService = classifyOnlyService;
    }

    @PostMapping("/classify-only")
    public Map<String, Long> runClassifyOnly(@RequestBody ClassifyOnlyRequest request) {
        String traceId = request.traceId();
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContext.current();
        }
        Long taskId = classifyOnlyService.runClassifyOnly(request.dataRecordId(), traceId);
        return Map.of("taskId", taskId);
    }

    public record ClassifyOnlyRequest(Long dataRecordId, String traceId) {
    }
}
