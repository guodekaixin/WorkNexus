package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * search_similar_docs：检索同类历史文档与经验案例（离线桩）。
 */
public class SearchSimilarDocsTool implements AgentTool {

    @Override
    public String name() {
        return "search_similar_docs";
    }

    @Override
    public String description() {
        return "检索同类历史文档与经验案例";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"search_similar_docs\",\"matches\":0,\"status\":\"OK\"}";
    }
}
