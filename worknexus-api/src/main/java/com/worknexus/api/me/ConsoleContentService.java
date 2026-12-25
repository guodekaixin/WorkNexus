package com.worknexus.api.me;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.common.ApiConflictException;
import com.worknexus.api.common.ApiDuplicateException;
import com.worknexus.api.common.ApiNotFoundException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 顶级管理的内容维护：分类树、标签、文档标签与评测冻结保留集。
 * 所有入口位于 /api/console/**，由 RbacPolicy 限制为 top:console。
 */
@Service
public class ConsoleContentService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ConsoleContentService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<CategoryItem> categories() {
        return jdbcTemplate.query(
                "SELECT c.id, c.parent_id, c.name, c.sort, c.rule_expr, c.auto_classify, "
                        + "COUNT(d.id) AS document_count FROM category c "
                        + "LEFT JOIN document d ON d.category_id = c.id "
                        + "GROUP BY c.id ORDER BY c.sort, c.id",
                (rs, rowNum) -> new CategoryItem(
                        rs.getLong("id"),
                        rs.getObject("parent_id", Long.class),
                        rs.getString("name"),
                        rs.getInt("sort"),
                        parseRule(rs.getString("rule_expr")),
                        rs.getInt("auto_classify") == 1,
                        rs.getLong("document_count")));
    }

    @Transactional
    public CategoryItem createCategory(CategoryRequest request) {
        String name = validateName(request == null ? null : request.name());
        Long parentId = request.parentId();
        if (parentId != null && count("SELECT COUNT(*) FROM category WHERE id = ?", parentId) == 0) {
            throw new IllegalArgumentException("父分类不存在: " + parentId);
        }
        checkSiblingName(parentId, name, null);
        String ruleJson = normalizeRule(request.ruleExpr());
        int sort = request.sort() == null ? 0 : request.sort();
        int autoClassify = Boolean.FALSE.equals(request.autoClassify()) ? 0 : 1;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            java.sql.PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO category (parent_id, name, sort, rule_expr, auto_classify) "
                            + "VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, parentId);
            ps.setString(2, name);
            ps.setInt(3, sort);
            ps.setString(4, ruleJson);
            ps.setInt(5, autoClassify);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        long id = key == null ? 0L : key.longValue();
        return new CategoryItem(id, parentId, name, sort, parseRule(ruleJson), autoClassify == 1, 0);
    }

    @Transactional
    public CategoryItem updateCategory(Long id, CategoryRequest request) {
        requireCategory(id);
        String name = validateName(request == null ? null : request.name());
        Long parentId = request.parentId();
        if (parentId != null) {
            if (parentId.equals(id) || isDescendant(parentId, id)) {
                throw new IllegalArgumentException("父分类不能指向自身或后代");
            }
            if (count("SELECT COUNT(*) FROM category WHERE id = ?", parentId) == 0) {
                throw new IllegalArgumentException("父分类不存在: " + parentId);
            }
        }
        checkSiblingName(parentId, name, id);
        String ruleJson = normalizeRule(request.ruleExpr());
        int sort = request.sort() == null ? 0 : request.sort();
        int autoClassify = Boolean.FALSE.equals(request.autoClassify()) ? 0 : 1;
        jdbcTemplate.update(
                "UPDATE category SET parent_id = ?, name = ?, sort = ?, rule_expr = ?, "
                        + "auto_classify = ? WHERE id = ?",
                parentId, name, sort, ruleJson, autoClassify, id);
        long docCount = count("SELECT COUNT(*) FROM document WHERE category_id = ?", id);
        return new CategoryItem(id, parentId, name, sort, parseRule(ruleJson), autoClassify == 1, docCount);
    }

    @Transactional
    public Map<String, Object> deleteCategory(Long id) {
        requireCategory(id);
        if (count("SELECT COUNT(*) FROM category WHERE parent_id = ?", id) > 0) {
            throw new ApiDuplicateException("分类下存在子分类，不能删除");
        }
        if (count("SELECT COUNT(*) FROM document WHERE category_id = ?", id) > 0) {
            throw new ApiDuplicateException("分类已被文档引用，不能删除");
        }
        jdbcTemplate.update("DELETE FROM category WHERE id = ?", id);
        return Map.of("deleted", true, "categoryId", id);
    }

    public List<TagItem> tags() {
        return jdbcTemplate.query(
                "SELECT t.id, t.name, t.type, t.created_by, COUNT(dt.document_id) AS document_count "
                        + "FROM tag t LEFT JOIN doc_tag dt ON dt.tag_id = t.id "
                        + "GROUP BY t.id ORDER BY t.id",
                (rs, rowNum) -> new TagItem(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("type"),
                        rs.getObject("created_by", Long.class),
                        rs.getLong("document_count")));
    }

    @Transactional
    public TagItem createTag(TagRequest request) {
        String name = validateName(request == null ? null : request.name());
        String type = request.type() == null || request.type().isBlank() ? "PROJECT" : request.type().trim();
        if (count("SELECT COUNT(*) FROM tag WHERE name = ?", name) > 0) {
            throw new ApiDuplicateException("标签已存在: " + name);
        }
        Long operatorId = CurrentUser.get();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            java.sql.PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO tag (name, type, created_by) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, name);
            ps.setString(2, type);
            ps.setObject(3, operatorId);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        long id = key == null ? 0L : key.longValue();
        return new TagItem(id, name, type, operatorId, 0);
    }

    @Transactional
    public Map<String, Object> deleteTag(Long id) {
        if (count("SELECT COUNT(*) FROM tag WHERE id = ?", id) == 0) {
            throw new ApiNotFoundException("标签不存在");
        }
        jdbcTemplate.update("DELETE FROM doc_tag WHERE tag_id = ?", id);
        jdbcTemplate.update("DELETE FROM tag WHERE id = ?", id);
        return Map.of("deleted", true, "tagId", id);
    }

    @Transactional
    public Map<String, Object> setDocumentTags(Long documentId, DocumentTagsRequest request) {
        if (count("SELECT COUNT(*) FROM document WHERE id = ?", documentId) == 0) {
            throw new ApiNotFoundException("文档不存在");
        }
        List<Long> tagIds = request == null || request.tagIds() == null
                ? List.of() : request.tagIds().stream().filter(java.util.Objects::nonNull).distinct().toList();
        for (Long tagId : tagIds) {
            if (count("SELECT COUNT(*) FROM tag WHERE id = ?", tagId) == 0) {
                throw new IllegalArgumentException("标签不存在: " + tagId);
            }
        }
        jdbcTemplate.update("DELETE FROM doc_tag WHERE document_id = ?", documentId);
        for (Long tagId : tagIds) {
            jdbcTemplate.update(
                    "INSERT IGNORE INTO doc_tag (document_id, tag_id) VALUES (?, ?)", documentId, tagId);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documentId", documentId);
        body.put("tagIds", tagIds);
        return body;
    }

    public Map<String, Object> datasetSummary() {
        long total = count("SELECT COUNT(*) FROM eval_dataset");
        long holdout = count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(is_holdout, 0) = 1");
        long frozen = count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(frozen, 0) = 1");
        List<Map<String, Object>> runs = jdbcTemplate.queryForList(
                "SELECT id, prompt_version, model, dataset_size, fidelity, created_at "
                        + "FROM eval_run ORDER BY id DESC LIMIT 20");
        for (Map<String, Object> run : runs) {
            run.put("createdAt", toLocal(run.remove("created_at")));
            run.put("promptVersion", run.remove("prompt_version"));
            run.put("datasetSize", run.remove("dataset_size"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("total", total);
        body.put("holdout", holdout);
        body.put("frozen", frozen);
        body.put("runs", runs);
        return body;
    }

    @Transactional
    public Map<String, Object> freezeHoldout(Double ratio) {
        double safeRatio = ratio == null ? 0.2 : ratio;
        if (safeRatio < 0.05 || safeRatio > 0.5) {
            throw new IllegalArgumentException("ratio 需在 0.05-0.5 之间");
        }
        List<Long> allIds = jdbcTemplate.queryForList(
                "SELECT id FROM eval_dataset ORDER BY id", Long.class);
        int targetCount = (int) Math.ceil(allIds.size() * safeRatio);
        int frozen = 0;
        for (Long id : allIds) {
            if (frozen >= targetCount) break;
            frozen += jdbcTemplate.update(
                    "UPDATE eval_dataset SET frozen = 1, is_holdout = 1 "
                            + "WHERE id = ? AND COALESCE(frozen, 0) = 0", id);
        }
        return Map.of(
                "total", allIds.size(),
                "frozen", count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(frozen, 0) = 1"),
                "holdout", count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(is_holdout, 0) = 1"));
    }

    @Transactional
    public Map<String, Object> unfreezeHoldout() {
        jdbcTemplate.update("UPDATE eval_dataset SET frozen = 0, is_holdout = 0");
        return Map.of("frozen", 0, "holdout", 0);
    }

    private void requireCategory(Long id) {
        if (count("SELECT COUNT(*) FROM category WHERE id = ?", id) == 0) {
            throw new ApiNotFoundException("分类不存在");
        }
    }

    private boolean isDescendant(Long candidateId, Long ancestorId) {
        Long cursor = candidateId;
        int guard = 0;
        while (cursor != null && guard++ < 100) {
            if (cursor.equals(ancestorId)) {
                return true;
            }
            cursor = jdbcTemplate.query(
                    "SELECT parent_id FROM category WHERE id = ?",
                    rs -> rs.next() ? rs.getObject("parent_id", Long.class) : null,
                    cursor);
        }
        return false;
    }

    private void checkSiblingName(Long parentId, String name, Long excludeId) {
        long dup = parentId == null
                ? count("SELECT COUNT(*) FROM category WHERE parent_id IS NULL AND name = ? "
                        + "AND (? IS NULL OR id <> ?)", name, excludeId, excludeId)
                : count("SELECT COUNT(*) FROM category WHERE parent_id = ? AND name = ? "
                        + "AND (? IS NULL OR id <> ?)", parentId, name, excludeId, excludeId);
        if (dup > 0) {
            throw new ApiDuplicateException("同级分类已存在同名项: " + name);
        }
    }

    private static String validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("名称不能为空");
        }
        String trimmed = name.trim();
        if (trimmed.length() > 64) {
            throw new IllegalArgumentException("名称不能超过 64 个字符");
        }
        return trimmed;
    }

    private String normalizeRule(String ruleExpr) {
        if (ruleExpr == null || ruleExpr.isBlank()) {
            return null;
        }
        try {
            Object parsed = objectMapper.readValue(ruleExpr, Object.class);
            return objectMapper.writeValueAsString(parsed);
        } catch (Exception ex) {
            throw new IllegalArgumentException("ruleExpr 不是合法 JSON");
        }
    }

    private Object parseRule(String ruleExpr) {
        if (ruleExpr == null || ruleExpr.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(ruleExpr, Object.class);
        } catch (Exception ex) {
            return ruleExpr;
        }
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private static LocalDateTime toLocal(Object value) {
        if (value == null) return null;
        if (value instanceof Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof LocalDateTime ldt) return ldt;
        return LocalDateTime.parse(value.toString());
    }

    public record CategoryItem(
            Long id, Long parentId, String name, int sort, Object ruleExpr,
            boolean autoClassify, long documentCount) {
    }

    public record CategoryRequest(
            String name, Long parentId, Integer sort, String ruleExpr, Boolean autoClassify) {
    }

    public record TagItem(Long id, String name, String type, Long createdBy, long documentCount) {
    }

    public record TagRequest(String name, String type) {
    }

    public record DocumentTagsRequest(List<Long> tagIds) {
    }
}
