package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * create_task_draft：从文档识别任务项并生成任务书草稿，不直接发布（离线桩）。
 */
public class CreateTaskDraftTool implements AgentTool {

    @Override
    public String name() {
        return "create_task_draft";
    }

    @Override
    public String description() {
        return "从文档识别任务项，生成任务书草稿（不直接发布）";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"create_task_draft\",\"draft\":true,\"status\":\"OK\"}";
    }
}
