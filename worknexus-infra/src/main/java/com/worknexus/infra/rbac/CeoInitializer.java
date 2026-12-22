package com.worknexus.infra.rbac;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 顶级 CEO 初始化：应用就绪后，仅当 {@code user} 表为空时插入一条顶级 CEO
 * （角色 dataScope=ALL），幂等。
 *
 * <p>口令只保存 BCrypt 编码后的演示占位值，不写明文口令；V1 的 user 表尚未包含
 * 口令列，该常量预留给后续认证阶段落库使用。
 */
@Component
public class CeoInitializer {

    /** 顶级 CEO 用户名。 */
    public static final String CEO_USERNAME = "ceo";
    /** 顶级 CEO 角色编码（与 V2 种子一致）。 */
    public static final String CEO_ROLE_CODE = "CEO";
    /**
     * BCrypt 编码后的演示口令占位（非明文；格式带 {bcrypt} 前缀说明）。
     */
    public static final String CEO_PASSWORD_BCRYPT =
            "{bcrypt}$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private static final String CEO_REAL_NAME = "顶级CEO";
    private static final String DEFAULT_ROOT_DEPT_NAME = "集团总部";
    private static final String USER_ACTIVE = "ACTIVE";

    private final JdbcTemplate jdbcTemplate;

    public CeoInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        initCeoIfNeeded();
    }

    /**
     * 幂等初始化顶级 CEO。
     *
     * @return 实际插入了 CEO 时返回 true；user 表非空而跳过时返回 false
     */
    public boolean initCeoIfNeeded() {
        Integer userCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM `user`", Integer.class);
        if (userCount != null && userCount > 0) {
            return false;
        }
        Long roleId = ensureCeoRole();
        Long deptId = ensureRootDept();
        Long userId = insertCeoUser(deptId);
        jdbcTemplate.update(
                "INSERT IGNORE INTO user_role (user_id, role_id) VALUES (?, ?)", userId, roleId);
        return true;
    }

    private Long ensureCeoRole() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM role WHERE code = ?", Long.class, CEO_ROLE_CODE);
        if (!ids.isEmpty()) {
            return ids.get(0);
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

    private Long ensureRootDept() {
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

    private Long insertCeoUser(Long deptId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO `user` (username, real_name, dept_id, status, created_at) "
                            + "VALUES (?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, CEO_USERNAME);
            ps.setString(2, CEO_REAL_NAME);
            ps.setLong(3, deptId);
            ps.setString(4, USER_ACTIVE);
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
