package com.worknexus.pipeline;

import com.worknexus.domain.agent.Issue;
import com.worknexus.domain.agent.IssueCode;
import com.worknexus.domain.pipeline.ParsedDoc;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 格式合法校验：doc_type 枚举（大小写不敏感）与 reconstructedText JSON 结构/字段类型。
 * 字段类型口径与 W2 样例 {"doc_type":"周报表","amount":100} 一致。
 */
@Component
public class FormatValidator {

    private static final Set<String> ALLOWED_DOC_TYPES = Set.of("周报表", "月报表", "通知", "报告");

    private final ObjectMapper objectMapper = new ObjectMapper();

    public List<Issue> validate(ParsedDoc parsedDoc, String reconstructedText) {
        List<Issue> issues = new ArrayList<>();
        Map<String, Object> payload = parseObject(reconstructedText);
        if (payload == null) {
            issues.add(error(IssueCode.TYPE_MISMATCH,
                    "reconstructedText must be a valid JSON object"));
        } else {
            validateFieldTypes(payload, issues);
        }
        validateDocTypeEnum(parsedDoc, payload, issues);
        return issues;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseObject(String reconstructedText) {
        if (reconstructedText == null || reconstructedText.isBlank()) {
            return null;
        }
        try {
            Object parsed = objectMapper.readValue(reconstructedText, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                return (Map<String, Object>) map;
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void validateFieldTypes(Map<String, Object> payload, List<Issue> issues) {
        if (payload.containsKey("doc_type") && !(payload.get("doc_type") instanceof String)) {
            issues.add(error(IssueCode.TYPE_MISMATCH, "doc_type must be a string"));
        }
        if (payload.containsKey("amount") && !(payload.get("amount") instanceof Number)) {
            issues.add(error(IssueCode.TYPE_MISMATCH, "amount must be a number"));
        }
        if (payload.containsKey("sourceMapping")) {
            Object mapping = payload.get("sourceMapping");
            if (!(mapping instanceof List<?> items)) {
                issues.add(error(IssueCode.TYPE_MISMATCH, "sourceMapping must be an array"));
            } else {
                for (Object item : items) {
                    if (!(item instanceof Map<?, ?>)) {
                        issues.add(error(IssueCode.TYPE_MISMATCH,
                                "sourceMapping items must be objects"));
                        break;
                    }
                }
            }
        }
    }

    private void validateDocTypeEnum(
            ParsedDoc parsedDoc, Map<String, Object> payload, List<Issue> issues) {
        String docType = null;
        if (payload != null && payload.containsKey("doc_type")) {
            Object value = payload.get("doc_type");
            docType = value == null ? null : String.valueOf(value);
        }
        if ((docType == null || docType.isBlank()) && parsedDoc != null) {
            docType = parsedDoc.getDocType();
        }
        String normalized = docType == null ? null : docType.trim().toLowerCase(Locale.ROOT);
        if (normalized == null || !ALLOWED_DOC_TYPES.contains(normalized)) {
            issues.add(error(IssueCode.ENUM_OUT_OF_RANGE,
                    "doc_type out of range: " + docType));
        }
    }

    private Issue error(IssueCode code, String detail) {
        return new Issue(code.name(), "ERROR", detail);
    }
}
