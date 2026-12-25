package com.worknexus.api.auth;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审批 REST 入口：所有已登录用户可提交申请，仅顶级账户可审批。
 */
@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @PostMapping
    public ApprovalService.ApprovalItem submit(@RequestBody SubmitRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Long applicantId = CurrentUser.get();
        if (applicantId == null) {
            throw new IllegalArgumentException("未登录");
        }
        return approvalService.submit(applicantId, request.applyType(), request.payload());
    }

    @PostMapping("/{id}/decision")
    public ApprovalService.ApprovalItem decide(
            @PathVariable("id") Long approvalId,
            @RequestBody DecisionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Long operatorId = CurrentUser.get();
        if (operatorId == null) {
            throw new IllegalArgumentException("未登录");
        }
        return approvalService.decide(operatorId, approvalId, request.decision());
    }

    public record SubmitRequest(String applyType, Object payload) {
    }

    public record DecisionRequest(String decision) {
    }
}
