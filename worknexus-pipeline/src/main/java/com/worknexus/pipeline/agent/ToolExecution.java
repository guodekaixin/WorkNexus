package com.worknexus.pipeline.agent;

/**
 * 一次工具调用的结果；duplicate=true 表示同工具同参重复调用，直接复用上次结果。
 */
public record ToolExecution(
        String toolName,
        String argsJson,
        String result,
        boolean duplicate,
        long durationMs) {
}
