package com.worknexus.api.auth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * RBAC 读取：user_role -> role 树 -> role_permission。
 *
 * <p>解析规则：
 * <ul>
 *   <li>从用户被授予的角色出发，沿 role.parent_id 向上查找；无自身显式授权（GRANTED/INHERITED）的
 *       角色继承最近的已配置父角色权限。</li>
 *   <li>链上任意角色出现 grant_type=DENIED 的权限码一律剔除。</li>
 * </ul>
 */
@Service
public class RbacService {

    public static final String TIER_TOP = "TOP";
    public static final String TIER_UPPER = "UPPER";
    public static final String TIER_LOWER = "LOWER";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 三层层级推导：含 CEO -> TOP，含 VP 或 DEPT_MANAGER -> UPPER，其余 -> LOWER。
     */
    public static String tierOf(Collection<String> roleCodes) {
        if (roleCodes != null) {
            if (roleCodes.contains("CEO")) {
                return TIER_TOP;
            }
            if (roleCodes.contains("VP") || roleCodes.contains("DEPT_MANAGER")) {
                return TIER_UPPER;
            }
        }
        return TIER_LOWER;
    }

    public RbacService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public UserAccess loadAccess(Long userId) {
        if (userId == null) {
            return null;
        }
        List<Map<String, Object>> users = jdbcTemplate.queryForList(
                "SELECT id, username, status FROM `user` WHERE id = ?", userId);
        if (users.isEmpty()) {
            return null;
        }
        Map<String, Object> user = users.get(0);
        String status = user.get("status") == null ? null : String.valueOf(user.get("status"));
        if (!"ACTIVE".equalsIgnoreCase(status)) {
            return null;
        }
        String username = String.valueOf(user.get("username"));

        List<Long> assignedRoleIds = jdbcTemplate.queryForList(
                "SELECT role_id FROM user_role WHERE user_id = ? ORDER BY role_id",
                Long.class,
                userId);
        if (assignedRoleIds.isEmpty()) {
            return new UserAccess(
                    userId, username, List.of(), List.of(), tierOf(List.of()));
        }

        Map<Long, RoleNode> rolesById = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, parent_id, code FROM `role`",
                rs -> {
                    long id = rs.getLong("id");
                    long parentId = rs.getLong("parent_id");
                    Long parent = rs.wasNull() ? null : parentId;
                    rolesById.put(id, new RoleNode(id, parent, rs.getString("code")));
                });

        Map<Long, RoleGrants> grantsByRole = loadGrantRows();

        Set<String> roleCodes = new TreeSet<>();
        Set<String> effectivePermissions = new TreeSet<>();
        for (Long roleId : assignedRoleIds) {
            RoleNode assigned = rolesById.get(roleId);
            if (assigned == null) {
                continue;
            }
            if (assigned.code() != null) {
                roleCodes.add(assigned.code());
            }
            effectivePermissions.addAll(resolveRolePermissions(roleId, rolesById, grantsByRole));
        }
        return new UserAccess(
                userId,
                username,
                new ArrayList<>(roleCodes),
                new ArrayList<>(effectivePermissions),
                tierOf(roleCodes));
    }

    private Map<Long, RoleGrants> loadGrantRows() {
        Map<Long, RoleGrants> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT rp.role_id, p.code, rp.grant_type "
                        + "FROM role_permission rp JOIN permission p ON p.id = rp.permission_id",
                rs -> {
                    long roleId = rs.getLong("role_id");
                    RoleGrants grants = result.computeIfAbsent(roleId, k -> new RoleGrants());
                    String code = rs.getString("code");
                    String grantType = rs.getString("grant_type");
                    if (code == null) {
                        return;
                    }
                    if ("DENIED".equalsIgnoreCase(grantType)) {
                        grants.denied.add(code);
                    } else {
                        grants.granted.add(code);
                    }
                });
        return result;
    }

    private Set<String> resolveRolePermissions(
            Long startRoleId,
            Map<Long, RoleNode> rolesById,
            Map<Long, RoleGrants> grantsByRole) {
        List<Long> chain = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        Long current = startRoleId;
        while (current != null && visited.add(current)) {
            RoleNode node = rolesById.get(current);
            if (node == null) {
                break;
            }
            chain.add(current);
            current = node.parentId();
        }

        Set<String> granted = new LinkedHashSet<>();
        boolean foundConfiguredRole = false;
        for (Long roleId : chain) {
            if (!foundConfiguredRole) {
                RoleGrants own = grantsByRole.get(roleId);
                if (own != null && !own.granted.isEmpty()) {
                    granted.addAll(own.granted);
                    foundConfiguredRole = true;
                }
            }
        }

        Set<String> denied = new HashSet<>();
        for (Long roleId : chain) {
            RoleGrants grants = grantsByRole.get(roleId);
            if (grants != null) {
                denied.addAll(grants.denied);
            }
        }
        granted.removeAll(denied);
        return granted;
    }

    private static final class RoleGrants {
        private final Set<String> granted = new HashSet<>();
        private final Set<String> denied = new HashSet<>();
    }

    private record RoleNode(Long id, Long parentId, String code) {
    }

    public record UserAccess(
            Long userId,
            String username,
            List<String> roles,
            List<String> permissions,
            String tier) {

        public boolean hasPermission(String permission) {
            return permission != null && permissions.contains(permission);
        }
    }
}
