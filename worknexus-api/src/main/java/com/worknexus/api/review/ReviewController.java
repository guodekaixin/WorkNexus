package com.worknexus.api.review;

import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.infra.vector.VectorConfig;
import com.worknexus.pipeline.ReviewService;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.util.List;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 人工复核台 REST 入口：待复核列表、提交改判、采纳 Agent 结果。
 */
@RestController
@RequestMapping("/api/reviews")
@Import({
        ReviewService.class,
        SystemMessageService.class,
        ConversationService.class,
        FileAssetService.class,
        StorageConfig.class,
        VectorConfig.class
})
public class ReviewController {

    private final ReviewService reviewService;

    public ReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @GetMapping({"", "/"})
    public List<ReviewService.ReviewItem> listPending(
            @RequestParam(required = false) String status) {
        return reviewService.listPending(status);
    }

    @PostMapping("/{id}/submit")
    public ReviewService.SubmitResult submit(
            @PathVariable Long id, @RequestBody SubmitRequest request) {
        return reviewService.submit(
                id, request.humanPayload(), request.correctedCategoryId(), request.ruleExpr());
    }

    @PostMapping("/{id}/approve-agent")
    public ReviewService.SubmitResult approveAgent(@PathVariable Long id) {
        return reviewService.approveAgent(id);
    }

    public record SubmitRequest(String humanPayload, Long correctedCategoryId, String ruleExpr) {
    }
}
