package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * notify_owner：给归属人发通知或建会话（离线桩）。
 */
public class NotifyOwnerTool implements AgentTool {

    @Override
    public String name() {
        return "notify_owner";
    }

    @Override
    public String description() {
        return "给归属人发通知或建立会话";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"notify_owner\",\"notified\":false,\"status\":\"OK\"}";
    }
}
