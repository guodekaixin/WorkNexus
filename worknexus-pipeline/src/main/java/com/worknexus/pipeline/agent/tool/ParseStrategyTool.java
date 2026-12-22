package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * parse_strategy：按版面选择解析策略（离线桩）。
 */
public class ParseStrategyTool implements AgentTool {

    @Override
    public String name() {
        return "parse_strategy";
    }

    @Override
    public String description() {
        return "按版面选 OCR/表格还原等解析策略";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"parse_strategy\",\"strategy\":\"LAYOUT_AWARE\",\"status\":\"OK\"}";
    }
}
