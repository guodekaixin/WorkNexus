package com.worknexus.domain.rbac;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 数据范围 SQL 片段解析器：把 {@link UserCtx} 的数据范围翻译为可直接拼接到
 * WHERE 子句的 SQL 片段。
 *
 * <p>纯 Java，无 Spring 上下文，部门树通过构造器注入。
 */
public class DataScopeResolver {

    private final OrgTree orgTree;

    public DataScopeResolver(OrgTree orgTree) {
        this.orgTree = Objects.requireNonNull(orgTree, "orgTree must not be null");
    }

    /**
     * 解析数据范围过滤片段。
     *
     * @param ctx        用户上下文
     * @param deptCol    业务表部门列名
     * @param creatorCol 业务表创建人列名
     * @return 以 {@code " AND "} 开头的 WHERE 片段；范围非法/缺失时默认拒绝（{@code AND 1 = 0}）
     */
    public String resolveSqlFragment(UserCtx ctx, String deptCol, String creatorCol) {
        Objects.requireNonNull(deptCol, "deptCol must not be null");
        Objects.requireNonNull(creatorCol, "creatorCol must not be null");
        if (ctx == null || ctx.getDataScope() == null) {
            return " AND 1 = 0";
        }
        return switch (ctx.getDataScope()) {
            case SELF -> ctx.getId() == null
                    ? " AND 1 = 0"
                    : " AND " + creatorCol + " = " + ctx.getId();
            case DEPT -> ctx.getDeptId() == null
                    ? " AND 1 = 0"
                    : " AND " + deptCol + " = " + ctx.getDeptId();
            case DEPT_TREE -> {
                Set<Long> subtree = orgTree.subtreeIds(ctx.getDeptId());
                if (subtree.isEmpty()) {
                    yield " AND 1 = 0";
                }
                String ids = subtree.stream().map(String::valueOf).collect(Collectors.joining(","));
                yield " AND " + deptCol + " IN (" + ids + ")";
            }
            case ALL -> " AND 1 = 1";
        };
    }
}
