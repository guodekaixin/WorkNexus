package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * apply_patch：修改抽取草稿（离线桩）。
 */
public class ApplyPatchTool implements AgentTool {

    @Override
    public String name() {
        return "apply_patch";
    }

    @Override
    public String description() {
        return "修改抽取草稿，修正值必须带原文证据";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"apply_patch\",\"applied\":false,\"evidenceRequired\":true,\"status\":\"OK\"}";
    }
}
