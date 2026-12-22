package com.worknexus.common;

import java.util.UUID;

/**
 * 链路追踪上下文：基于 ThreadLocal 保存当前请求的 traceId，纯 JDK 实现。
 */
public final class TraceContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void set(String traceId) {
        CURRENT.set(traceId);
    }

    public static String current() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    public static String getOrCreate() {
        String existing = CURRENT.get();
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        String generated = newTraceId();
        CURRENT.set(generated);
        return generated;
    }
}
