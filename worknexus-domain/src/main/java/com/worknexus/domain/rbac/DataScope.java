package com.worknexus.domain.rbac;

/**
 * 数据范围级别（开发文档 3.x RBAC 设计）。
 */
public enum DataScope {
    /** 仅本人创建的数据 */
    SELF,
    /** 本部门数据 */
    DEPT,
    /** 本部门及所有下级部门数据 */
    DEPT_TREE,
    /** 全部数据 */
    ALL
}
