package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * escalate_to_human：带证据链转人工复核（离线桩）。
 */
public class EscalateToHumanTool implements AgentTool {

    @Override
    public String name() {
        return "escalate_to_human";
    }

    @Override
    public String description() {
        return "带证据链转人工复核";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"escalate_to_human\",\"escalated\":true,\"status\":\"OK\"}";
    }
}
