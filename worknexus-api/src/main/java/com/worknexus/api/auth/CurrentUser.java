package com.worknexus.api.auth;

/**
 * 当前请求已认证用户上下文（ThreadLocal，由 AuthFilter 设置并在 finally 清理）。
 */
public final class CurrentUser {

    private static final ThreadLocal<Long> HOLDER = new ThreadLocal<>();

    private CurrentUser() {
    }

    public static void set(Long userId) {
        HOLDER.set(userId);
    }

    public static Long get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
