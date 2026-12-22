package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * query_category_tree：查询分类树与规则（离线桩）。
 */
public class QueryCategoryTreeTool implements AgentTool {

    @Override
    public String name() {
        return "query_category_tree";
    }

    @Override
    public String description() {
        return "查询分类树与规则用于归类推理";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"query_category_tree\",\"categories\":0,\"status\":\"OK\"}";
    }
}
