package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * CLASSIFY 阶段桩：按 category.rule_expr 做简单 doc_type 相等匹配；无命中返回 categoryId=null、confidence=0。
 */
@Component
public class ClassifyStage {

    private final JdbcTemplate jdbcTemplate;

    public ClassifyStage(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Result classify(ParsedDoc parsedDoc) {
        List<CategoryRule> rules = jdbcTemplate.query(
                "SELECT id, rule_expr FROM category WHERE auto_classify = 1 ORDER BY sort ASC, id ASC",
                (rs, rowNum) -> new CategoryRule(rs.getLong("id"), rs.getString("rule_expr")));
        for (CategoryRule rule : rules) {
            if (matchesRule(rule.ruleExpr(), parsedDoc)) {
                return new Result(rule.categoryId(), 1.0);
            }
        }
        return new Result(null, 0.0);
    }

    private boolean matchesRule(String ruleExpr, ParsedDoc parsedDoc) {
        if (ruleExpr == null || ruleExpr.isBlank()) {
            return false;
        }
        try {
            return matchesCondition(JsonLite.parse(ruleExpr), parsedDoc);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean matchesCondition(Object node, ParsedDoc parsedDoc) {
        if (!(node instanceof Map<?, ?> map)) {
            return false;
        }
        if (map.containsKey("and")) {
            if (!(map.get("and") instanceof List<?> conditions)) {
                return false;
            }
            for (Object condition : conditions) {
                if (!matchesCondition(condition, parsedDoc)) {
                    return false;
                }
            }
            return true;
        }
        if (map.containsKey("or")) {
            if (!(map.get("or") instanceof List<?> conditions)) {
                return false;
            }
            for (Object condition : conditions) {
                if (matchesCondition(condition, parsedDoc)) {
                    return true;
                }
            }
            return false;
        }
        Object field = map.get("field");
        Object op = map.get("op");
        Object value = map.get("value");
        if (!"doc_type".equals(field)) {
            return false;
        }
        if (op != null && !"==".equals(op) && !"=".equals(op)) {
            return false;
        }
        if (parsedDoc.getDocType() == null || value == null) {
            return false;
        }
        return parsedDoc.getDocType().equals(String.valueOf(value));
    }

    public record Result(Long categoryId, double confidence) {
    }

    private record CategoryRule(Long categoryId, String ruleExpr) {
    }
}
