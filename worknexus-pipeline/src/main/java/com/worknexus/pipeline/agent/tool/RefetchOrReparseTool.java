package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * refetch_or_reparse：例外场景换策略重新解析（离线桩）。
 */
public class RefetchOrReparseTool implements AgentTool {

    @Override
    public String name() {
        return "refetch_or_reparse";
    }

    @Override
    public String description() {
        return "换解析策略、区域重 OCR 或拆分重试";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"refetch_or_reparse\",\"attempt\":1,\"status\":\"OK\"}";
    }
}
