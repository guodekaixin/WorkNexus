package com.worknexus.api.pipeline;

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
        ProgressHub.class
})
public class ClassifyOnlyController {

    private final ClassifyOnlyService classifyOnlyService;

    public ClassifyOnlyController(ClassifyOnlyService classifyOnlyService) {
        this.classifyOnlyService = classifyOnlyService;
    }

    @PostMapping("/classify-only")
    public Map<String, Long> runClassifyOnly(@RequestBody ClassifyOnlyRequest request) {
        Long taskId = classifyOnlyService.runClassifyOnly(request.dataRecordId(), request.traceId());
        return Map.of("taskId", taskId);
    }

    public record ClassifyOnlyRequest(Long dataRecordId, String traceId) {
    }
}
