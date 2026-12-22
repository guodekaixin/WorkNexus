package com.worknexus.domain.rbac;

/**
 * 角色树节点（轻量 POJO）。{@code parentId} 为 {@code null} 表示顶级角色，
 * 角色树用于权限继承判定。
 */
public class RoleNode {

    private final Long id;
    private final Long parentId;
    private final String code;
    private final DataScope dataScope;

    public RoleNode(Long id, Long parentId, String code, DataScope dataScope) {
        this.id = id;
        this.parentId = parentId;
        this.code = code;
        this.dataScope = dataScope;
    }

    public Long getId() {
        return id;
    }

    public Long getParentId() {
        return parentId;
    }

    public String getCode() {
        return code;
    }

    public DataScope getDataScope() {
        return dataScope;
    }
}
