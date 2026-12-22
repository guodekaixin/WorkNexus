package com.worknexus.pipeline.agent;

import java.util.HashMap;
import java.util.Map;

/**
 * 单次 Agent 运行的工具调用会话：维护同工具同参重复调用缓存。
 */
public final class ToolSession {

    private final ToolRegistry registry;
    private final Map<String, ToolExecution> executed = new HashMap<>();

    ToolSession(ToolRegistry registry) {
        this.registry = registry;
    }

    public ToolExecution execute(String toolName, String argsJson) {
        AgentTool tool = registry.require(toolName);
        String normalizedArgs = argsJson == null || argsJson.isBlank() ? "{}" : argsJson.trim();
        String key = tool.name() + "\n" + normalizedArgs;
        ToolExecution previous = executed.get(key);
        if (previous != null) {
            return new ToolExecution(tool.name(), normalizedArgs, previous.result(), true, 0L);
        }
        long startNanos = System.nanoTime();
        String result = tool.execute(normalizedArgs);
        long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        ToolExecution execution = new ToolExecution(tool.name(), normalizedArgs, result, false, durationMs);
        executed.put(key, execution);
        return execution;
    }
}
