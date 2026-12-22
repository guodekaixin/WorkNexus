package com.worknexus.pipeline.agent.tool;

import com.worknexus.pipeline.agent.AgentTool;

/**
 * ocr_region：对指定区域重做 OCR（离线桩）。
 */
public class OcrRegionTool implements AgentTool {

    @Override
    public String name() {
        return "ocr_region";
    }

    @Override
    public String description() {
        return "对指定区域重做 OCR";
    }

    @Override
    public String execute(String argsJson) {
        return "{\"tool\":\"ocr_region\",\"region\":\"FULL_PAGE\",\"status\":\"OK\"}";
    }
}
