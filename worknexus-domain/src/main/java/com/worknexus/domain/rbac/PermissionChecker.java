package com.worknexus.domain.rbac;

import java.util.Objects;
import java.util.Set;

/**
 * 权限与数据范围越权拦截器：功能权限 + 数据范围双重校验，任一不满足返回 false。
 *
 * <p>纯 Java，依赖通过构造器注入，不引入 Spring 上下文。
 */
public class PermissionChecker {

    private final OrgTree orgTree;
    private final Set<String> grantedPermissions;

    /**
     * @param orgTree            部门树（用于 DEPT_TREE 子树判定）
     * @param grantedPermissions 当前用户已授权功能权限码集合；为 null 视为空集
     */
    public PermissionChecker(OrgTree orgTree, Set<String> grantedPermissions) {
        this.orgTree = Objects.requireNonNull(orgTree, "orgTree must not be null");
        this.grantedPermissions = grantedPermissions == null ? Set.of() : Set.copyOf(grantedPermissions);
    }

    /** 未注入任何功能权限的拦截器：功能权限校验一律拒绝。 */
    public PermissionChecker(OrgTree orgTree) {
        this(orgTree, Set.of());
    }

    /**
     * 使用构造器注入的已授权权限集合进行功能权限 + 数据范围校验。
     */
    public boolean canAccess(UserCtx user, String permissionCode, Long resourceDeptId, Long resourceCreatorId) {
        return canAccess(user, grantedPermissions, permissionCode, resourceDeptId, resourceCreatorId);
    }

    /**
     * 显式传入已授权权限集合进行功能权限 + 数据范围校验（功能权限与数据范围均通过才返回 true）。
     */
    public boolean canAccess(UserCtx user, Set<String> permissions, String permissionCode,
                             Long resourceDeptId, Long resourceCreatorId) {
        if (user == null || permissionCode == null || permissionCode.isBlank()) {
            return false;
        }
        Set<String> effectivePermissions = permissions == null ? Set.of() : permissions;
        if (!effectivePermissions.contains(permissionCode)) {
            return false;
        }
        DataScope scope = user.getDataScope();
        if (scope == null) {
            return false;
        }
        return switch (scope) {
            case SELF -> resourceCreatorId != null
                    && user.getId() != null
                    && resourceCreatorId.equals(user.getId());
            case DEPT -> resourceDeptId != null
                    && user.getDeptId() != null
                    && resourceDeptId.equals(user.getDeptId());
            case DEPT_TREE -> resourceDeptId != null
                    && user.getDeptId() != null
                    && orgTree.subtreeIds(user.getDeptId()).contains(resourceDeptId);
            case ALL -> true;
        };
    }
}
