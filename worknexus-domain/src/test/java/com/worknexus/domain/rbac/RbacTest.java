package com.worknexus.domain.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * W1-3 RBAC 单元测试：部门树/角色树递归、数据范围解析、越权拦截。
 */
class RbacTest {

    /** 3 级部门树：1 -> {2, 3}；2 -> {4, 5}；4 -> {6}（另含一个 4 级叶子验证无层级限制）。 */
    private static OrgTree threeLevelDeptTree() {
        return new OrgTree(List.of(
                new DeptNode(1L, null, "集团"),
                new DeptNode(2L, 1L, "研发中心"),
                new DeptNode(3L, 1L, "市场部"),
                new DeptNode(4L, 2L, "后端组"),
                new DeptNode(5L, 2L, "前端组"),
                new DeptNode(6L, 4L, "平台小组")
        ));
    }

    private static RoleTree roleTree() {
        return new RoleTree(List.of(
                new RoleNode(1L, null, "CEO", DataScope.ALL),
                new RoleNode(2L, 1L, "VP", DataScope.DEPT_TREE),
                new RoleNode(3L, 2L, "DEPT_MANAGER", DataScope.DEPT),
                new RoleNode(4L, 3L, "STAFF", DataScope.SELF)
        ));
    }

    // ---------- 部门树递归 ----------

    @Test
    void deptTreeRecursesAllLevelsForDeptTreeScope() {
        OrgTree tree = threeLevelDeptTree();

        assertEquals(Set.of(2L, 3L, 4L, 5L, 6L), tree.descendantIds(1L));
        assertEquals(Set.of(4L, 5L, 6L), tree.descendantIds(2L));
        assertEquals(Set.of(6L), tree.descendantIds(4L));
        assertTrue(tree.descendantIds(6L).isEmpty());
        assertTrue(tree.descendantIds(999L).isEmpty());

        assertTrue(tree.isAncestor(1L, 6L));
        assertTrue(tree.isAncestor(2L, 6L));
        assertTrue(tree.isAncestor(4L, 6L));
        assertFalse(tree.isAncestor(3L, 6L));
        assertFalse(tree.isAncestor(6L, 6L));
        assertFalse(tree.isAncestor(6L, 1L));

        // DEPT_TREE：研发中心(2) 的用户可访问 3 级部门 6（平台小组）
        assertTrue(tree.subtreeIds(2L).containsAll(Set.of(2L, 4L, 5L, 6L)));

        PermissionChecker checker = new PermissionChecker(tree, Set.of("doc:read"));
        UserCtx deptTreeUser = new UserCtx(100L, 2L, DataScope.DEPT_TREE);
        // 3 级部门 6（平台小组）在 2 的子树内：放行
        assertTrue(checker.canAccess(deptTreeUser, "doc:read", 6L, 999L));
        assertTrue(checker.canAccess(deptTreeUser, "doc:read", 4L, 999L));
        assertTrue(checker.canAccess(deptTreeUser, "doc:read", 2L, 999L));
        // 兄弟部门（市场部 3）不在子树内，拒绝
        assertFalse(checker.canAccess(deptTreeUser, "doc:read", 3L, 999L));
        // 上级集团（1）不是 2 的后代，拒绝
        assertFalse(checker.canAccess(deptTreeUser, "doc:read", 1L, 999L));
    }

    @Test
    void dataScopeResolverProducesSqlFragments() {
        OrgTree tree = threeLevelDeptTree();
        DataScopeResolver resolver = new DataScopeResolver(tree);

        UserCtx self = new UserCtx(100L, 2L, DataScope.SELF);
        assertEquals(" AND creator_id = 100",
                resolver.resolveSqlFragment(self, "dept_id", "creator_id"));

        UserCtx dept = new UserCtx(100L, 2L, DataScope.DEPT);
        assertEquals(" AND dept_id = 2",
                resolver.resolveSqlFragment(dept, "dept_id", "creator_id"));

        UserCtx deptTree = new UserCtx(100L, 2L, DataScope.DEPT_TREE);
        assertEquals(" AND dept_id IN (2,4,5,6)",
                resolver.resolveSqlFragment(deptTree, "dept_id", "creator_id"));

        UserCtx all = new UserCtx(100L, 2L, DataScope.ALL);
        assertEquals(" AND 1 = 1",
                resolver.resolveSqlFragment(all, "dept_id", "creator_id"));

        // 非法/缺失上下文默认拒绝
        assertEquals(" AND 1 = 0",
                resolver.resolveSqlFragment(null, "dept_id", "creator_id"));
    }

    // ---------- SELF 越权拦截 ----------

    @Test
    void selfScopeDeniesOtherCreator() {
        OrgTree tree = threeLevelDeptTree();
        UserCtx user = new UserCtx(100L, 2L, DataScope.SELF);
        PermissionChecker checker = new PermissionChecker(tree, Set.of("doc:read"));

        // 本人创建：放行
        assertTrue(checker.canAccess(user, "doc:read", 2L, 100L));
        // 别人的 creator：越权拦截（即使同部门）
        assertFalse(checker.canAccess(user, "doc:read", 2L, 200L));
        assertFalse(checker.canAccess(user, "doc:read", 2L, null));
    }

    // ---------- DEPT 跨部门拦截 ----------

    @Test
    void deptScopeDeniesCrossDept() {
        OrgTree tree = threeLevelDeptTree();
        UserCtx user = new UserCtx(100L, 2L, DataScope.DEPT);
        PermissionChecker checker = new PermissionChecker(tree, Set.of("doc:read"));

        // 同部门：放行（creator 不同也允许）
        assertTrue(checker.canAccess(user, "doc:read", 2L, 999L));
        // 跨部门：拒绝
        assertFalse(checker.canAccess(user, "doc:read", 3L, 100L));
        // 下级部门不属于 DEPT 范围：拒绝
        assertFalse(checker.canAccess(user, "doc:read", 4L, 100L));
    }

    // ---------- ALL 放行 ----------

    @Test
    void allScopeAllowsEverything() {
        OrgTree tree = threeLevelDeptTree();
        UserCtx user = new UserCtx(100L, 1L, DataScope.ALL);
        PermissionChecker checker = new PermissionChecker(tree, Set.of("doc:read"));

        assertTrue(checker.canAccess(user, "doc:read", 3L, 999L));
        assertTrue(checker.canAccess(user, "doc:read", 6L, 888L));
        assertTrue(checker.canAccess(user, "doc:read", null, null));
    }

    // ---------- 功能权限 ----------

    @Test
    void missingFunctionPermissionIsDeniedEvenForAllScope() {
        OrgTree tree = threeLevelDeptTree();
        UserCtx user = new UserCtx(100L, 1L, DataScope.ALL);
        PermissionChecker checker = new PermissionChecker(tree, Set.of("doc:read"));

        assertTrue(checker.canAccess(user, "doc:read", 3L, 999L));
        assertFalse(checker.canAccess(user, "doc:write", 3L, 999L));
        assertFalse(checker.canAccess(user, null, 3L, 999L));
        // 未注入权限的构造器：功能权限一律拒绝
        assertFalse(new PermissionChecker(tree).canAccess(user, "doc:read", 3L, 999L));
        // null 用户拒绝
        assertFalse(checker.canAccess(null, "doc:read", 3L, 999L));
    }

    // ---------- 角色树继承 ----------

    @Test
    void roleTreeResolvesDescendantsAndAncestors() {
        RoleTree tree = roleTree();

        assertEquals(Set.of(2L, 3L, 4L), tree.descendantIds(1L));
        assertEquals(Set.of(3L, 4L), tree.descendantIds(2L));
        assertTrue(tree.isAncestor(1L, 4L));
        assertTrue(tree.isAncestor(2L, 3L));
        assertFalse(tree.isAncestor(4L, 1L));
        assertFalse(tree.isAncestor(1L, 1L));
        assertTrue(tree.subtreeIds(2L).containsAll(Set.of(2L, 3L, 4L)));
    }
}
