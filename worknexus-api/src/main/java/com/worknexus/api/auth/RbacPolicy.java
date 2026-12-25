package com.worknexus.api.auth;

import java.util.Set;

/**
 * 最小可用 RBAC 映射：按 HTTP method + path 计算所需权限码；无匹配返回 null（仅要求已登录）。
 */
public final class RbacPolicy {

    public static final String DOC_READ = "doc:read";
    public static final String DOC_WRITE = "doc:write";
    public static final String DOC_DISTRIBUTE = "doc:distribute";
    public static final String TASK_WRITE = "task:write";
    public static final String USER_MANAGE = "user:manage";
    public static final String ROLE_MANAGE = "role:manage";
    public static final String TOP_CONSOLE = "top:console";

    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "DELETE");
    private static final Set<String> TASK_WRITE_METHODS = Set.of("POST", "PUT");

    private RbacPolicy() {
    }

    public static String requiredPermission(String method, String path) {
        String m = method == null ? "" : method.toUpperCase();
        String p = path == null ? "" : path;

        // 顶级控制台及其子路径仅顶级（top:console）可访问
        if (under(p, "/api/console")) {
            return TOP_CONSOLE;
        }
        // 审批决定仅顶级可调用；提交审批（POST /api/approvals）仅要求已登录
        if ("POST".equals(m)
                && p.startsWith("/api/approvals/")
                && p.endsWith("/decision")) {
            return TOP_CONSOLE;
        }

        // 下发：具体规则优先于 /api/documents/** 的 doc:write
        if ("POST".equals(m)) {
            if (under(p, "/api/distribution") || under(p, "/api/distributions")) {
                return DOC_DISTRIBUTE;
            }
            if (p.startsWith("/api/documents/")
                    && (p.endsWith("/share") || p.endsWith("/distribute"))) {
                return DOC_DISTRIBUTE;
            }
        }

        // 管理端点（当前无 Controller，保留映射）
        if (under(p, "/api/users") || under(p, "/api/user")) {
            return USER_MANAGE;
        }
        if (under(p, "/api/roles") || under(p, "/api/role")) {
            return ROLE_MANAGE;
        }

        if (WRITE_METHODS.contains(m)) {
            if (under(p, "/api/imports")
                    || under(p, "/api/pipeline")
                    || under(p, "/api/files")
                    || under(p, "/api/documents")
                    || under(p, "/api/classify")
                    || under(p, "/api/smart-classify")) {
                return DOC_WRITE;
            }
        }

        if (TASK_WRITE_METHODS.contains(m)) {
            if (under(p, "/api/tasks") || under(p, "/api/reviews")) {
                return TASK_WRITE;
            }
        }

        if ("GET".equals(m)) {
            if (under(p, "/api/documents")
                    || under(p, "/api/imports")
                    || under(p, "/api/pipeline")
                    || under(p, "/api/tasks")
                    || under(p, "/api/chat")
                    || under(p, "/api/audit")
                    || under(p, "/api/audit-logs")
                    || under(p, "/api/eval")
                    || under(p, "/api/metrics")
                    || under(p, "/api/files")
                    || under(p, "/api/distributions")) {
                return DOC_READ;
            }
        }

        return null;
    }

    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
