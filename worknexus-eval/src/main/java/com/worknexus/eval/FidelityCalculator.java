package com.worknexus.eval;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 保真度计算（设计 7.1）：gold 标注的信息点被重构结果 sourceMapping 覆盖的比例。
 * 纯函数，无 Spring 依赖，便于单测。
 */
@Component
public class FidelityCalculator {

    private final ObjectMapper objectMapper = new ObjectMapper();

    public double computeFidelity(String goldPayloadJson, String candidatePayloadJson) {
        Map<?, ?> gold = parseObject(goldPayloadJson);
        if (gold == null) {
            return 1.0;
        }
        Object rawInfoPoints = gold.get("infoPoints");
        if (!(rawInfoPoints instanceof List<?> infoPoints) || infoPoints.isEmpty()) {
            return 1.0;
        }

        Set<String> sources = extractSources(parseObject(candidatePayloadJson));
        if (sources.isEmpty()) {
            return 0.0;
        }

        int covered = 0;
        for (Object point : infoPoints) {
            if (point instanceof String text && sources.contains(text.trim())) {
                covered++;
            }
        }
        return (double) covered / infoPoints.size();
    }

    private Set<String> extractSources(Map<?, ?> candidate) {
        Set<String> sources = new HashSet<>();
        if (candidate == null) {
            return sources;
        }
        Object rawMapping = candidate.get("sourceMapping");
        if (!(rawMapping instanceof List<?> mapping)) {
            return sources;
        }
        for (Object item : mapping) {
            if (item instanceof Map<?, ?> entry) {
                Object source = entry.get("source");
                if (source instanceof String text) {
                    sources.add(text.trim());
                }
            }
        }
        return sources;
    }

    private Map<?, ?> parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                return map;
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
