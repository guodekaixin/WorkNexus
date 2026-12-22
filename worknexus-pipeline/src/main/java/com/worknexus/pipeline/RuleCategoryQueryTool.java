package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 规则版分类查询工具：从 category 表读 rule_expr(JSON)，按 sort 升序逐条匹配
 * parsed.docType 与 rule_expr.and[].value，命中即收集该 categoryId。
 *
 * <p>W3/W6 将换成 LLM 版实现同一 {@link CategoryQueryTool} 接口。
 */
@Component
public class RuleCategoryQueryTool implements CategoryQueryTool {

    private final JdbcTemplate jdbcTemplate;

    public RuleCategoryQueryTool(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<Long> query(ParsedDoc parsedDoc) {
        List<CategoryRule> rules = jdbcTemplate.query(
                "SELECT id, rule_expr FROM category ORDER BY sort ASC, id ASC",
                (rs, rowNum) -> new CategoryRule(rs.getLong("id"), rs.getString("rule_expr")));
        List<Long> matched = new ArrayList<>();
        for (CategoryRule rule : rules) {
            if (matchesRule(rule.ruleExpr(), parsedDoc)) {
                matched.add(rule.categoryId());
            }
        }
        return matched;
    }

    private boolean matchesRule(String ruleExpr, ParsedDoc parsedDoc) {
        if (ruleExpr == null || ruleExpr.isBlank() || parsedDoc == null) {
            return false;
        }
        try {
            Object node = JsonLite.parse(ruleExpr);
            if (!(node instanceof Map<?, ?> map)) {
                return false;
            }
            Object andNode = map.get("and");
            if (!(andNode instanceof List<?> conditions) || conditions.isEmpty()) {
                return false;
            }
            for (Object condition : conditions) {
                if (!matchesCondition(condition, parsedDoc)) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean matchesCondition(Object condition, ParsedDoc parsedDoc) {
        if (!(condition instanceof Map<?, ?> map)) {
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

    private record CategoryRule(Long categoryId, String ruleExpr) {
    }
}
