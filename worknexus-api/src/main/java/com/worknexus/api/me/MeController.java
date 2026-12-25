package com.worknexus.api.me;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.common.ApiNotFoundException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 员工个人空间 REST 入口。
 */
@RestController
@RequestMapping("/api/me")
public class MeController {

    private final MeService meService;

    public MeController(MeService meService) {
        this.meService = meService;
    }

    @GetMapping("/profile")
    public MeService.Profile profile() {
        MeService.Profile profile = meService.profile(requireUser());
        if (profile == null) {
            throw new ApiNotFoundException("用户不存在");
        }
        return profile;
    }

    @GetMapping("/phone")
    public Map<String, Object> fullPhone() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("phone", meService.fullPhone(requireUser()));
        return body;
    }

    @GetMapping("/profile-views")
    public List<MeService.ProfileViewItem> profileViews(
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return meService.profileViews(requireUser(), limit);
    }

    @GetMapping("/tasks")
    public MeService.MyTasks tasks() {
        return meService.tasks(requireUser());
    }

    private static Long requireUser() {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw new IllegalArgumentException("未登录");
        }
        return userId;
    }
}
