package com.worknexus.pipeline;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 保真度/覆盖率计算（设计 5.5）：按 reconstructedText 里的 sourceMapping
 * （「原文片段 -> 字段」对象数组）计算覆盖率。每项代表一个原文信息点，
 * 原文片段与非空字段同时存在才算被覆盖；缺少 sourceMapping 字段时返回 1.0（兼容 W2 样例）。
 */
@Component
public class CoverageCalculator {

    /** 开发时定值：信息无损覆盖率阈值（设计 5.5【开发时定】）。 */
    public static final double LOSSLESS_THRESHOLD = 0.8;

    private static final List<String> FRAGMENT_KEYS = List.of(
            "source", "original", "originalText", "fragment", "sourceText",
            "text", "snippet", "原文片段", "原文");

    private static final List<String> FIELD_KEYS = List.of(
            "field", "fields", "mappedField", "targetField", "target", "字段");

    public double compute(String reconstructedText) {
        Map<String, Object> payload;
        try {
            payload = JsonLite.parseObject(reconstructedText);
        } catch (RuntimeException ex) {
            // JSON 非法由 FormatValidator 报 TYPE_MISMATCH，这里按无映射处理避免重复噪声
            return 1.0;
        }
        return compute(payload);
    }

    public double compute(Map<String, Object> payload) {
        if (payload == null || !payload.containsKey("sourceMapping") || payload.get("sourceMapping") == null) {
            return 1.0;
        }
        Object rawMapping = payload.get("sourceMapping");
        if (!(rawMapping instanceof List<?> mapping)) {
            return 0.0;
        }
        if (mapping.isEmpty()) {
            return 1.0;
        }
        int covered = 0;
        for (Object item : mapping) {
            if (item instanceof Map<?, ?> entry
                    && hasFragment(entry)
                    && hasField(entry)) {
                covered++;
            }
        }
        return (double) covered / mapping.size();
    }

    private boolean hasFragment(Map<?, ?> entry) {
        for (String key : FRAGMENT_KEYS) {
            Object value = entry.get(key);
            if (value instanceof String text && !text.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private boolean hasField(Map<?, ?> entry) {
        for (String key : FIELD_KEYS) {
            if (!entry.containsKey(key)) {
                continue;
            }
            Object value = entry.get(key);
            if (value instanceof String text && !text.isBlank()) {
                return true;
            }
            if (value instanceof Collection<?> collection && !collection.isEmpty()) {
                return true;
            }
            if (value instanceof Map<?, ?> nested && !nested.isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
