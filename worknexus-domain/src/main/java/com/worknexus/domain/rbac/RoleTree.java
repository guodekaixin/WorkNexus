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
 * 角色树（由 {@link RoleNode} 列表构建）：用于角色层级与权限继承判定，
 * 支持任意层级（无深度限制）。
 */
public class RoleTree {

    private final Map<Long, RoleNode> nodesById;
    private final Map<Long, List<Long>> childrenByParent;

    public RoleTree(List<RoleNode> nodes) {
        Objects.requireNonNull(nodes, "nodes must not be null");
        Map<Long, RoleNode> byId = new HashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        for (RoleNode node : nodes) {
            Objects.requireNonNull(node, "node must not be null");
            Objects.requireNonNull(node.getId(), "role id must not be null");
            byId.put(node.getId(), node);
        }
        for (RoleNode node : byId.values()) {
            Long parentId = node.getParentId();
            if (parentId != null && byId.containsKey(parentId)) {
                children.computeIfAbsent(parentId, k -> new ArrayList<>()).add(node.getId());
            }
        }
        this.nodesById = Collections.unmodifiableMap(byId);
        this.childrenByParent = Collections.unmodifiableMap(children);
        this.childrenByParent.values().forEach(list -> list.sort(Long::compareTo));
    }

    /**
     * 递归返回指定角色的全部下级角色 id（多级、无层级限制，不含自身）。
     */
    public Set<Long> descendantIds(Long roleId) {
        if (roleId == null || !nodesById.containsKey(roleId)) {
            return Collections.emptySet();
        }
        Set<Long> result = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        queue.add(roleId);
        while (!queue.isEmpty()) {
            Long current = queue.poll();
            for (Long childId : childrenByParent.getOrDefault(current, Collections.emptyList())) {
                if (result.add(childId)) {
                    queue.add(childId);
                }
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * 返回指定角色的子树 id（含自身及所有下级角色）。
     */
    public Set<Long> subtreeIds(Long roleId) {
        if (roleId == null || !nodesById.containsKey(roleId)) {
            return Collections.emptySet();
        }
        Set<Long> result = new LinkedHashSet<>();
        result.add(roleId);
        result.addAll(descendantIds(roleId));
        return Collections.unmodifiableSet(result);
    }

    /**
     * 判断 {@code ancestorId} 是否为 {@code nodeId} 的祖先角色（严格祖先，不含自身）。
     */
    public boolean isAncestor(Long ancestorId, Long nodeId) {
        if (ancestorId == null || nodeId == null) {
            return false;
        }
        RoleNode current = nodesById.get(nodeId);
        if (current == null) {
            return false;
        }
        Set<Long> visited = new LinkedHashSet<>();
        Long parentId = current.getParentId();
        while (parentId != null && visited.add(parentId)) {
            if (parentId.equals(ancestorId)) {
                return true;
            }
            RoleNode parent = nodesById.get(parentId);
            if (parent == null) {
                break;
            }
            parentId = parent.getParentId();
        }
        return false;
    }

    public boolean contains(Long roleId) {
        return roleId != null && nodesById.containsKey(roleId);
    }

    public RoleNode get(Long roleId) {
        return roleId == null ? null : nodesById.get(roleId);
    }
}
