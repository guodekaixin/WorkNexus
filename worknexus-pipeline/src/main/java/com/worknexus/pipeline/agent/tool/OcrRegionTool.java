package com.worknexus.pipeline.agent.tool;

import com.worknexus.infra.ocr.OcrProvider;
import com.worknexus.infra.ocr.OcrResult;
import com.worknexus.pipeline.agent.AgentTool;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/**
 * ocr_region：对指定区域重做 OCR；传入 imageBase64 时调用 OcrProvider，否则保持原桩返回。
 */
public class OcrRegionTool implements AgentTool {

    private final OcrProvider ocrProvider;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OcrRegionTool(OcrProvider ocrProvider) {
        this.ocrProvider = ocrProvider;
    }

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
        String imageBase64 = extractImageBase64(argsJson);
        if (imageBase64 == null) {
            return "{\"tool\":\"ocr_region\",\"region\":\"FULL_PAGE\",\"status\":\"OK\"}";
        }
        if (ocrProvider == null) {
            return result("EMPTY", "");
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(imageBase64);
            String mime = extractMime(argsJson);
            OcrResult ocrResult = ocrProvider.recognize(bytes, mime);
            if (ocrResult == null || !ocrResult.hasText()) {
                return result("EMPTY", "");
            }
            return result("OK", ocrResult.text());
        } catch (RuntimeException ex) {
            return result("EMPTY", "");
        }
    }

    private String result(String status, String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tool", "ocr_region");
        body.put("status", status);
        body.put("text", text);
        return objectMapper.writeValueAsString(body);
    }

    private Map<?, ?> parseArgs(String argsJson) {
        if (argsJson == null || argsJson.isBlank()) {
            return null;
        }
        try {
            Object parsed = objectMapper.readValue(argsJson, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                return map;
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String extractImageBase64(String argsJson) {
        Map<?, ?> args = parseArgs(argsJson);
        if (args == null) {
            return null;
        }
        Object value = args.get("imageBase64");
        if (value instanceof String text && !text.isBlank()) {
            return text;
        }
        return null;
    }

    private String extractMime(String argsJson) {
        Map<?, ?> args = parseArgs(argsJson);
        if (args != null && args.get("mime") instanceof String mime && !mime.isBlank()) {
            return mime;
        }
        return "image/png";
    }
}
