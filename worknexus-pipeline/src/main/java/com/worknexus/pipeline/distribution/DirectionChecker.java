package com.worknexus.pipeline.distribution;

import com.worknexus.common.ForbiddenException;
import com.worknexus.domain.rbac.DataScope;
import com.worknexus.domain.rbac.DeptNode;
import com.worknexus.domain.rbac.OrgTree;
import com.worknexus.domain.rbac.RoleNode;
import com.worknexus.domain.rbac.RoleTree;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 下发方向校验：组织树 + 角色树双重判定，禁止下级向上级下发文档（40303），
 * 允许上级→下级（DOWNWARD）与平级（PEER）。
 */
@Service
public class DirectionChecker {

    private static final String FORBIDDEN_CODE = "40303";
    private static final String FORBIDDEN_MESSAGE = "禁止下级向上级下发文档";

    private final JdbcTemplate jdbcTemplate;

    public DirectionChecker(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void checkDistributeDirection(Long sourceUserId, Long targetUserId) {
        OrgTree orgTree = loadOrgTree();
        RoleTree roleTree = loadRoleTree();
        Long sourceDept = deptOf(sourceUserId);
        Long targetDept = deptOf(targetUserId);
        if (orgTree.isAncestor(targetDept, sourceDept)) {
            throw new ForbiddenException(FORBIDDEN_CODE, FORBIDDEN_MESSAGE);
        }
        Set<Long> sourceRoles = rolesOf(sourceUserId);
        Set<Long> targetRoles = rolesOf(targetUserId);
        for (Long targetRole : targetRoles) {
            for (Long sourceRole : sourceRoles) {
                if (roleTree.isAncestor(targetRole, sourceRole)) {
                    throw new ForbiddenException(FORBIDDEN_CODE, FORBIDDEN_MESSAGE);
                }
            }
        }
    }

    public String directionOf(Long sourceUserId, Long targetUserId) {
        OrgTree orgTree = loadOrgTree();
        Long sourceDept = deptOf(sourceUserId);
        Long targetDept = deptOf(targetUserId);
        return orgTree.isAncestor(sourceDept, targetDept) ? "DOWNWARD" : "PEER";
    }

    private OrgTree loadOrgTree() {
        List<DeptNode> nodes = jdbcTemplate.query(
                "SELECT id, parent_id, name FROM dept",
                (rs, rowNum) -> new DeptNode(
                        rs.getObject("id", Long.class),
                        rs.getObject("parent_id", Long.class),
                        rs.getString("name")));
        return new OrgTree(nodes);
    }

    private RoleTree loadRoleTree() {
        List<RoleNode> nodes = jdbcTemplate.query(
                "SELECT id, parent_id, code, data_scope FROM role",
                (rs, rowNum) -> new RoleNode(
                        rs.getObject("id", Long.class),
                        rs.getObject("parent_id", Long.class),
                        rs.getString("code"),
                        DataScope.valueOf(rs.getString("data_scope"))));
        return new RoleTree(nodes);
    }

    private Long deptOf(Long userId) {
        List<Long> depts = jdbcTemplate.query(
                "SELECT dept_id FROM `user` WHERE id = ?",
                (rs, rowNum) -> rs.getObject("dept_id", Long.class),
                userId);
        return depts.isEmpty() ? null : depts.get(0);
    }

    private Set<Long> rolesOf(Long userId) {
        return new HashSet<>(jdbcTemplate.queryForList(
                "SELECT role_id FROM user_role WHERE user_id = ?", Long.class, userId));
    }
}
