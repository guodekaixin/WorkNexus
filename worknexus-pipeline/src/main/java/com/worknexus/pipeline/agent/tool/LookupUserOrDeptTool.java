package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * lookup_user_or_dept：解析文中人名或部门名到系统实体（离线桩）。
 */
public class LookupUserOrDeptTool implements AgentTool {

    @Override
    public String name() {
        return "lookup_user_or_dept";
    }

    @Override
    public String description() {
        return "解析文中人名或部门名到系统实体";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"lookup_user_or_dept\",\"matches\":0,\"status\":\"OK\"}";
    }
}
