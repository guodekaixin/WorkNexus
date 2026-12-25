package com.worknexus.api.auth;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 顶级控制台 REST 入口：仅拥有 top:console 权限的顶级账户可访问。
 */
@RestController
@RequestMapping("/api/console")
public class ConsoleController {

    private final ConsoleService consoleService;

    public ConsoleController(ConsoleService consoleService) {
        this.consoleService = consoleService;
    }

    @GetMapping("/summary")
    public ConsoleService.Summary summary() {
        return consoleService.summary();
    }

    @GetMapping("/users")
    public List<ConsoleService.UserItem> users() {
        return consoleService.listUsers();
    }

    @PostMapping("/users")
    public ConsoleService.CreatedUser createUser(
            @RequestBody ConsoleService.CreateUserRequest request) {
        return consoleService.createUser(request);
    }

    @PatchMapping("/users/{id}/status")
    public ConsoleService.ToggledStatus updateUserStatus(
            @PathVariable("id") Long userId,
            @RequestBody ConsoleService.StatusRequest request) {
        return consoleService.updateUserStatus(userId, request);
    }

    @GetMapping("/approvals")
    public List<ApprovalService.ApprovalItem> approvals() {
        return consoleService.listApprovals();
    }

    @GetMapping("/audit")
    public List<ConsoleService.AuditItem> audit() {
        return consoleService.listRecentAudit();
    }
}
