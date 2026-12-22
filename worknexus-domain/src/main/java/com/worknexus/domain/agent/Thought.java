package com.worknexus.domain.agent;

/**
 * ReAct 单步思考结果：选定工具与工具入参 JSON。
 */
public record Thought(String toolName, String argsJson) {
}
