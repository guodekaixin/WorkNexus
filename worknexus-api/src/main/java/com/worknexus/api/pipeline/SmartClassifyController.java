package com.worknexus.api.pipeline;

import com.worknexus.common.TraceContext;
import com.worknexus.infra.ocr.OcrConfig;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.pipeline.ClassifyStage;
import com.worknexus.pipeline.ParseStage;
import com.worknexus.pipeline.ProgressHub;
import com.worknexus.pipeline.SmartClassifyService;
import com.worknexus.pipeline.agent.ModelGatewayConfig;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能分类三级策略 REST 入口：POST /api/pipeline/classify-smart。
 */
@RestController
@RequestMapping("/api/pipeline")
@Import({
        SmartClassifyService.class,
        ParseStage.class,
        ClassifyStage.class,
        ModelGatewayConfig.class,
        ProgressHub.class,
        StorageConfig.class,
        OcrConfig.class
})
public class SmartClassifyController {

    private final SmartClassifyService smartClassifyService;

    public SmartClassifyController(SmartClassifyService smartClassifyService) {
        this.smartClassifyService = smartClassifyService;
    }

    @PostMapping("/classify-smart")
    public SmartClassifyResponse classifySmart(@RequestBody SmartClassifyRequest request) {
        String traceId = request.traceId();
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContext.current();
        }
        SmartClassifyService.SmartClassifyResult result =
                smartClassifyService.classify(request.dataRecordId(), traceId);
        return new SmartClassifyResponse(
                result.categoryId(),
                result.basisType(),
                result.confidence(),
                result.needHuman());
    }

    public record SmartClassifyRequest(Long dataRecordId, String traceId) {
    }

    public record SmartClassifyResponse(
            Long categoryId, String basisType, double confidence, boolean needHuman) {
    }
}
