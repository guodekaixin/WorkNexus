package com.worknexus.domain.rbac;

/**
 * 部门树节点（轻量 POJO）。{@code parentId} 为 {@code null} 表示顶级部门。
 */
public class DeptNode {

    private final Long id;
    private final Long parentId;
    private final String name;

    public DeptNode(Long id, Long parentId, String name) {
        this.id = id;
        this.parentId = parentId;
        this.name = name;
    }

    public Long getId() {
        return id;
    }

    public Long getParentId() {
        return parentId;
    }

    public String getName() {
        return name;
    }
}
