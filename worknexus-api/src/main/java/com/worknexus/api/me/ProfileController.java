package com.worknexus.api.me;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.RbacService;
import com.worknexus.api.common.ApiNotFoundException;
import com.worknexus.common.ForbiddenException;
import com.worknexus.common.TraceContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 员工名片访问：跨范围查看必须声明用途并留下 CROSS_SCOPE_READ 审计，供「谁看过我的信息」查询。
 */
@RestController
@RequestMapping("/api/profiles")
public class ProfileController {

    private final MeService meService;
    private final JdbcTemplate jdbcTemplate;

    public ProfileController(MeService meService, JdbcTemplate jdbcTemplate) {
        this.meService = meService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/{id}")
    public MeService.Profile view(
            @PathVariable("id") Long targetId,
            @RequestParam(value = "purpose", required = false) String purpose) {
        Long viewerId = CurrentUser.get();
        if (viewerId == null) {
            throw new IllegalArgumentException("未登录");
        }
        MeService.Profile target = meService.profile(targetId);
        if (target == null) {
            throw new ApiNotFoundException("用户不存在");
        }
        if (viewerId.equals(targetId)) {
            return target;
        }
        if (purpose == null || purpose.isBlank()) {
            throw new IllegalArgumentException("查看他人名片必须填写 purpose");
        }
        String purposeText = purpose.trim();
        if (purposeText.length() > 256) {
            throw new IllegalArgumentException("purpose 不能超过 256 个字符");
        }
        String viewerTier = RbacService.tierOf(meService.rolesOf(viewerId));
        String scope;
        if (RbacService.TIER_TOP.equals(viewerTier)) {
            scope = "ALL";
        } else if (RbacService.TIER_UPPER.equals(viewerTier) && inSubtree(viewerId, target.deptId())) {
            scope = "DEPT_TREE";
        } else {
            throw new ForbiddenException("40304", "无权查看该用户名片");
        }
        meService.recordAudit(
                viewerId, "CROSS_SCOPE_READ", "USER", targetId, scope, purposeText,
                TraceContext.current());
        return target;
    }

    private boolean inSubtree(Long viewerId, Long targetDeptId) {
        if (targetDeptId == null) {
            return false;
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT id, parent_id FROM dept");
        Map<Long, List<Long>> childrenByParent = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Long id = ((Number) row.get("id")).longValue();
            Object parentObj = row.get("parent_id");
            Long parent = parentObj == null ? null : ((Number) parentObj).longValue();
            childrenByParent.computeIfAbsent(parent, key -> new ArrayList<>()).add(id);
        }
        Long viewerDeptId = jdbcTemplate.queryForObject(
                "SELECT dept_id FROM `user` WHERE id = ?", Long.class, viewerId);
        if (viewerDeptId == null) {
            return false;
        }
        Set<Long> visited = new HashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        queue.add(viewerDeptId);
        visited.add(viewerDeptId);
        while (!queue.isEmpty()) {
            Long current = queue.poll();
            if (current.equals(targetDeptId)) {
                return true;
            }
            for (Long child : childrenByParent.getOrDefault(current, List.of())) {
                if (visited.add(child)) {
                    queue.add(child);
                }
            }
        }
        return false;
    }
}
