package com.worknexus.pipeline.agent;

/**
 * Agent 工具统一接口：名称、描述、按 JSON 入参执行并返回 JSON 结果字符串。
 */
public interface AgentTool {

    String name();

    String description();

    String execute(String argsJson);
}
