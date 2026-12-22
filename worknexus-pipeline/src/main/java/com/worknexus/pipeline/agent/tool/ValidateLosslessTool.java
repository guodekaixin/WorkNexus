package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * validate_lossless：校验重构结果是否覆盖原文全部信息（离线桩）。
 */
public class ValidateLosslessTool implements AgentTool {

    @Override
    public String name() {
        return "validate_lossless";
    }

    @Override
    public String description() {
        return "校验重构结果是否覆盖原文全部信息";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"validate_lossless\",\"lossless\":true,\"status\":\"OK\"}";
    }
}
