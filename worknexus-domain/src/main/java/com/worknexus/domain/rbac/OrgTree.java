package com.worknexus.domain.rbac;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 部门树（由 {@link DeptNode} 列表构建）。支持任意层级（无深度限制）的
 * 后代递归查询与祖先判定。
 */
public class OrgTree {

    private final Map<Long, DeptNode> nodesById;
    private final Map<Long, List<Long>> childrenByParent;

    public OrgTree(List<DeptNode> nodes) {
        Objects.requireNonNull(nodes, "nodes must not be null");
        Map<Long, DeptNode> byId = new HashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        for (DeptNode node : nodes) {
            Objects.requireNonNull(node, "node must not be null");
            Objects.requireNonNull(node.getId(), "dept id must not be null");
            byId.put(node.getId(), node);
        }
        for (DeptNode node : byId.values()) {
            Long parentId = node.getParentId();
            if (parentId != null && byId.containsKey(parentId)) {
                children.computeIfAbsent(parentId, k -> new ArrayList<>()).add(node.getId());
            }
        }
        this.nodesById = Collections.unmodifiableMap(byId);
        this.childrenByParent = Collections.unmodifiableMap(children);
        // 保证子节点顺序稳定
        this.childrenByParent.values().forEach(list -> list.sort(Long::compareTo));
    }

    /**
     * 递归返回指定部门的全部下级部门 id（多级、无层级限制，不含自身）。
     */
    public Set<Long> descendantIds(Long deptId) {
        if (deptId == null || !nodesById.containsKey(deptId)) {
            return Collections.emptySet();
        }
        Set<Long> result = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        queue.add(deptId);
        while (!queue.isEmpty()) {
            Long current = queue.poll();
            for (Long childId : childrenByParent.getOrDefault(current, Collections.emptyList())) {
                if (result.add(childId)) { // 防御脏数据中的环
                    queue.add(childId);
                }
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * 返回指定部门的子树 id（含自身及所有下级部门）。
     */
    public Set<Long> subtreeIds(Long deptId) {
        if (deptId == null || !nodesById.containsKey(deptId)) {
            return Collections.emptySet();
        }
        Set<Long> result = new LinkedHashSet<>();
        result.add(deptId);
        result.addAll(descendantIds(deptId));
        return Collections.unmodifiableSet(result);
    }

    /**
     * 判断 {@code ancestorId} 是否为 {@code nodeId} 的祖先（严格祖先，不含自身）。
     */
    public boolean isAncestor(Long ancestorId, Long nodeId) {
        if (ancestorId == null || nodeId == null) {
            return false;
        }
        DeptNode current = nodesById.get(nodeId);
        if (current == null) {
            return false;
        }
        Set<Long> visited = new LinkedHashSet<>();
        Long parentId = current.getParentId();
        while (parentId != null && visited.add(parentId)) {
            if (parentId.equals(ancestorId)) {
                return true;
            }
            DeptNode parent = nodesById.get(parentId);
            if (parent == null) {
                break;
            }
            parentId = parent.getParentId();
        }
        return false;
    }

    public boolean contains(Long deptId) {
        return deptId != null && nodesById.containsKey(deptId);
    }

    public DeptNode get(Long deptId) {
        return deptId == null ? null : nodesById.get(deptId);
    }
}
