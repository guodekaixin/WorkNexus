package com.worknexus.pipeline.agent;

/**
 * Agent 一次运行的输出：重构文本、agent_run 主键与最终状态（SUCCESS/ESCALATED）。
 */
public record AgentRunResult(String reconstructedText, Long runId, String status) {
}
