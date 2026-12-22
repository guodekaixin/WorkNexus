package com.worknexus.api.distribution;

import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.AuditService;
import com.worknexus.pipeline.distribution.AclService;
import com.worknexus.pipeline.distribution.DirectionChecker;
import com.worknexus.pipeline.distribution.DistributionService;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 文档下发 REST 入口：下发、接收/拒绝/撤回、我的下发列表与只读查看。
 */
@RestController
@RequestMapping("/api")
@Import({DistributionService.class, DirectionChecker.class, AclService.class, AuditService.class})
public class DistributionController {

    private final DistributionService distributionService;

    public DistributionController(DistributionService distributionService) {
        this.distributionService = distributionService;
    }

    @PostMapping("/documents/{id}/distribute")
    public Map<String, Object> distribute(
            @PathVariable("id") Long documentId, @RequestBody DistributeRequest request) {
        List<Long> ids = distributionService.distribute(
                request.sourceOwnerId(),
                documentId,
                request.targetUserIds(),
                Boolean.TRUE.equals(request.withCopy()),
                TraceContext.current());
        return Map.of("ids", ids);
    }

    @PostMapping("/distributions/{id}/accept")
    public Map<String, Object> accept(
            @PathVariable("id") Long distributionId, @RequestBody UserRequest request) {
        distributionService.accept(distributionId, request.userId());
        return Map.of("ok", true);
    }

    @PostMapping("/distributions/{id}/reject")
    public Map<String, Object> reject(
            @PathVariable("id") Long distributionId, @RequestBody UserRequest request) {
        distributionService.reject(distributionId, request.userId());
        return Map.of("ok", true);
    }

    @PostMapping("/distributions/{id}/revoke")
    public Map<String, Object> revoke(
            @PathVariable("id") Long distributionId, @RequestBody UserRequest request) {
        distributionService.revoke(distributionId, request.userId());
        return Map.of("ok", true);
    }

    @GetMapping("/distributions/mine")
    public List<Map<String, Object>> mine(
            @RequestParam("userId") Long userId,
            @RequestParam(value = "box", required = false) String box) {
        return distributionService.listMine(userId, box);
    }

    @GetMapping("/documents/{id}/view")
    public Map<String, Object> view(
            @PathVariable("id") Long documentId, @RequestParam("userId") Long userId) {
        return distributionService.view(documentId, userId);
    }

    public record DistributeRequest(
            Long sourceOwnerId, List<Long> targetUserIds, Boolean withCopy) {
    }

    public record UserRequest(Long userId) {
    }
}
