package com.worknexus.infra.rbac;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 顶级角色与根部门初始化工具：仅提供幂等的 ensure 方法供首次访问 bootstrap 复用，
 * 应用启动时不再自动插入任何账号。
 */
@Component
public class CeoInitializer {

    /** 顶级 CEO 角色编码（与 V2 种子一致）。 */
    public static final String CEO_ROLE_CODE = "CEO";

    private static final String CEO_REAL_NAME = "顶级CEO";
    private static final String DEFAULT_ROOT_DEPT_NAME = "集团总部";

    private final JdbcTemplate jdbcTemplate;

    public CeoInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 确保存在 code=CEO 且 data_scope=ALL 的顶级角色，返回角色 id。
     */
    public Long ensureCeoRole() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, data_scope FROM role WHERE code = ?", CEO_ROLE_CODE);
        if (!rows.isEmpty()) {
            Map<String, Object> row = rows.get(0);
            Long id = ((Number) row.get("id")).longValue();
            Object dataScope = row.get("data_scope");
            if (!"ALL".equals(dataScope == null ? null : String.valueOf(dataScope))) {
                jdbcTemplate.update(
                        "UPDATE role SET data_scope = 'ALL' WHERE id = ?", id);
            }
            return id;
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO role (parent_id, code, name, data_scope) VALUES (NULL, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, CEO_ROLE_CODE);
            ps.setString(2, CEO_REAL_NAME);
            ps.setString(3, "ALL");
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    /**
     * 确保存在顶级根部门（parent_id IS NULL），返回部门 id。
     */
    public Long ensureRootDept() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM dept WHERE parent_id IS NULL ORDER BY id LIMIT 1", Long.class);
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO dept (parent_id, name, sort) VALUES (NULL, ?, 0)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, DEFAULT_ROOT_DEPT_NAME);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    private static Long requireKey(KeyHolder keyHolder) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return a generated key");
        }
        return key.longValue();
    }
}
