package com.worknexus.domain.rbac;

/**
 * 用户上下文（轻量 POJO）：数据范围解析与越权判定的输入。
 */
public class UserCtx {

    private final Long id;
    private final Long deptId;
    private final DataScope dataScope;

    public UserCtx(Long id, Long deptId, DataScope dataScope) {
        this.id = id;
        this.deptId = deptId;
        this.dataScope = dataScope;
    }

    public Long getId() {
        return id;
    }

    public Long getDeptId() {
        return deptId;
    }

    public DataScope getDataScope() {
        return dataScope;
    }
}
