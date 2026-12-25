package com.worknexus.api.auth;

import com.worknexus.api.common.PhoneCipher;
import com.worknexus.common.TraceContext;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 顶级控制台服务：概览统计、账号分发与启停、审批/审计查询。
 */
@Service
public class ConsoleService {

    private static final String USER_ACTIVE = "ACTIVE";
    private static final String USER_DISABLED = "DISABLED";
    private static final String TIER_UPPER = "UPPER";
    private static final String TIER_LOWER = "LOWER";
    private static final int USERNAME_MIN_LENGTH = 3;
    private static final int USERNAME_MAX_LENGTH = 64;
    private static final int PASSWORD_MIN_LENGTH = 8;
    private static final int PASSWORD_MAX_LENGTH = 128;
    private static final int REAL_NAME_MAX_LENGTH = 64;
    private static final String DEFAULT_REAL_NAME = "普通账户";
    private static final int AUDIT_LIMIT = 50;

    private final JdbcTemplate jdbcTemplate;
    private final ApprovalService approvalService;
    private final PhoneCipher phoneCipher;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ConsoleService(
            JdbcTemplate jdbcTemplate, ApprovalService approvalService, PhoneCipher phoneCipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.approvalService = approvalService;
        this.phoneCipher = phoneCipher;
    }

    public Summary summary() {
        long userCount = queryCount("SELECT COUNT(*) FROM `user`");
        Map<String, Long> tierCounts = new LinkedHashMap<>();
        tierCounts.put(RbacService.TIER_TOP, 0L);
        tierCounts.put(RbacService.TIER_UPPER, 0L);
        tierCounts.put(RbacService.TIER_LOWER, 0L);
        jdbcTemplate.query(
                "SELECT tier, COUNT(*) AS cnt FROM ("
                        + "SELECT CASE "
                        + "WHEN MAX(CASE WHEN r.code = 'CEO' THEN 1 ELSE 0 END) = 1 THEN 'TOP' "
                        + "WHEN MAX(CASE WHEN r.code IN ('VP', 'DEPT_MANAGER') THEN 1 ELSE 0 END) = 1 "
                        + "THEN 'UPPER' ELSE 'LOWER' END AS tier "
                        + "FROM `user` u "
                        + "LEFT JOIN user_role ur ON ur.user_id = u.id "
                        + "LEFT JOIN `role` r ON r.id = ur.role_id "
                        + "GROUP BY u.id) t GROUP BY tier",
                rs -> {
                    tierCounts.put(rs.getString("tier"), rs.getLong("cnt"));
                });
        long pendingApprovals = queryCount(
                "SELECT COUNT(*) FROM approval WHERE status = 'PENDING'");
        long documentCount = queryCount("SELECT COUNT(*) FROM document");
        long taskCount = queryCount("SELECT COUNT(*) FROM process_task");
        long auditCount = queryCount("SELECT COUNT(*) FROM audit_log");
        return new Summary(
                userCount, tierCounts, pendingApprovals, documentCount, taskCount, auditCount);
    }

    public List<UserItem> listUsers() {
        Map<Long, List<String>> rolesByUser = loadRolesByUser();
        return jdbcTemplate.query(
                "SELECT id, username, real_name, dept_id, status, is_top_admin, created_at "
                        + "FROM `user` ORDER BY id",
                (rs, rowNum) -> {
                    Long userId = rs.getLong("id");
                    List<String> roles = rolesByUser.getOrDefault(userId, List.of());
                    long deptRaw = rs.getLong("dept_id");
                    Long deptId = rs.wasNull() ? null : deptRaw;
                    int topFlag = rs.getInt("is_top_admin");
                    boolean isTopAdmin = !rs.wasNull() && topFlag == 1;
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    return new UserItem(
                            userId,
                            rs.getString("username"),
                            rs.getString("real_name"),
                            deptId,
                            rs.getString("status"),
                            roles,
                            RbacService.tierOf(roles),
                            isTopAdmin,
                            toLocalDateTime(createdAt));
                });
    }

    @Transactional
    public CreatedUser createUser(CreateUserRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String username = validateUsername(request.username());
        String password = validatePassword(request.password());
        String realName = normalizeRealName(request.realName());
        String tier = validateTier(request.tier());
        String roleCode = TIER_UPPER.equals(tier) ? "VP" : "STAFF";
        Long deptId = resolveDeptId(request.deptId());
        String phone = request.phone();
        String phoneMasked = PhoneCipher.mask(phone);
        byte[] phoneEncrypted = phoneCipher.encrypt(phone);

        Integer existing = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE username = ?", Integer.class, username);
        if (existing != null && existing > 0) {
            throw new IllegalArgumentException("用户名已存在");
        }
        Long roleId = findRoleId(roleCode);
        if (roleId == null) {
            throw new IllegalArgumentException("角色不存在: " + roleCode);
        }
        Long operatorId = CurrentUser.get();
        if (operatorId == null) {
            throw new IllegalArgumentException("未登录");
        }

        Long userId;
        try {
            userId = insertUser(username, realName, deptId, PasswordHasher.hash(password),
                    phoneMasked, phoneEncrypted);
        } catch (DuplicateKeyException ex) {
            throw new IllegalArgumentException("用户名已存在");
        }
        jdbcTemplate.update(
                "INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", userId, roleId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("tier", tier);
        payload.put("roleCode", roleCode);
        String payloadJson = objectMapper.writeValueAsString(payload);
        jdbcTemplate.update(
                "INSERT INTO approval (apply_type, applicant_id, approver_id, payload, status, "
                        + "created_at, handled_at) VALUES ('ROLE', ?, ?, ?, 'APPROVED', NOW(), NOW())",
                operatorId, operatorId, payloadJson);
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, data_scope, "
                        + "purpose, trace_id, created_at) "
                        + "VALUES (?, 'TOP_DISTRIBUTED_ACCOUNT', 'USER', ?, 'ALL', ?, ?, NOW())",
                operatorId, userId, "顶级分发账号", TraceContext.current());
        return new CreatedUser(userId, username, tier, List.of(roleCode));
    }

    @Transactional
    public ToggledStatus updateUserStatus(Long targetUserId, StatusRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String status = validateStatus(request.status());
        if (targetUserId == null) {
            throw new IllegalArgumentException("用户 ID 不能为空");
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, is_top_admin FROM `user` WHERE id = ?", targetUserId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("用户不存在: " + targetUserId);
        }
        Map<String, Object> row = rows.get(0);
        boolean isTopAdmin = toBoolean(row.get("is_top_admin"));
        Long operatorId = CurrentUser.get();
        if (USER_DISABLED.equals(status)
                && (isTopAdmin || targetUserId.equals(operatorId))) {
            throw new IllegalArgumentException("禁止停用顶级账户或当前登录者本人");
        }
        jdbcTemplate.update(
                "UPDATE `user` SET status = ? WHERE id = ?", status, targetUserId);
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, data_scope, "
                        + "purpose, trace_id, created_at) "
                        + "VALUES (?, 'TOP_TOGGLE_USER_STATUS', 'USER', ?, 'ALL', ?, ?, NOW())",
                operatorId, targetUserId, "顶级启停账号 " + status, TraceContext.current());
        return new ToggledStatus(targetUserId, status);
    }

    public List<ApprovalService.ApprovalItem> listApprovals() {
        return approvalService.listAll();
    }

    public List<AuditItem> listRecentAudit() {
        return jdbcTemplate.query(
                "SELECT id, operator_id, action, target_type, target_id, created_at "
                        + "FROM audit_log ORDER BY id DESC LIMIT ?",
                (rs, rowNum) -> {
                    long operatorRaw = rs.getLong("operator_id");
                    Long operatorId = rs.wasNull() ? null : operatorRaw;
                    long targetRaw = rs.getLong("target_id");
                    Long targetId = rs.wasNull() ? null : targetRaw;
                    return new AuditItem(
                            rs.getLong("id"),
                            operatorId,
                            rs.getString("action"),
                            rs.getString("target_type"),
                            targetId,
                            toLocalDateTime(rs.getTimestamp("created_at")));
                },
                AUDIT_LIMIT);
    }

    private Map<Long, List<String>> loadRolesByUser() {
        Map<Long, List<String>> result = new LinkedHashMap<>();
        jdbcTemplate.query(
                "SELECT ur.user_id, r.code FROM user_role ur "
                        + "JOIN `role` r ON r.id = ur.role_id ORDER BY ur.user_id, r.code",
                rs -> {
                    Long userId = rs.getLong("user_id");
                    String code = rs.getString("code");
                    if (code != null) {
                        result.computeIfAbsent(userId, key -> new ArrayList<>()).add(code);
                    }
                });
        return result;
    }

    private Long insertUser(
            String username, String realName, Long deptId, String passwordHash,
            String phoneMasked, byte[] phoneEncrypted) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO `user` (username, real_name, dept_id, status, password_hash, "
                            + "phone, phone_cipher, is_top_admin, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, realName);
            ps.setLong(3, deptId);
            ps.setString(4, USER_ACTIVE);
            ps.setString(5, passwordHash);
            ps.setString(6, phoneMasked);
            ps.setBytes(7, phoneEncrypted);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return a generated key");
        }
        return key.longValue();
    }

    private Long resolveDeptId(Long deptId) {
        if (deptId == null) {
            List<Long> rootIds = jdbcTemplate.queryForList(
                    "SELECT id FROM dept WHERE parent_id IS NULL ORDER BY id LIMIT 1", Long.class);
            if (rootIds.isEmpty()) {
                throw new IllegalArgumentException("根部门不存在");
            }
            return rootIds.get(0);
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dept WHERE id = ?", Integer.class, deptId);
        if (count == null || count == 0) {
            throw new IllegalArgumentException("部门不存在: " + deptId);
        }
        return deptId;
    }

    private Long findRoleId(String code) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM `role` WHERE code = ? ORDER BY id LIMIT 1", Long.class, code);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private long queryCount(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private static String validateUsername(String username) {
        if (username == null) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        String trimmed = username.trim();
        if (trimmed.length() < USERNAME_MIN_LENGTH || trimmed.length() > USERNAME_MAX_LENGTH) {
            throw new IllegalArgumentException("用户名长度需为 3-64 个字符");
        }
        return trimmed;
    }

    private static String validatePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("口令不能为空");
        }
        if (password.length() < PASSWORD_MIN_LENGTH || password.length() > PASSWORD_MAX_LENGTH) {
            throw new IllegalArgumentException("口令长度需为 8-128 个字符");
        }
        return password;
    }

    private static String normalizeRealName(String realName) {
        if (realName == null || realName.isBlank()) {
            return DEFAULT_REAL_NAME;
        }
        String trimmed = realName.trim();
        if (trimmed.length() > REAL_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("realName 长度不能超过 64 个字符");
        }
        return trimmed;
    }

    private static String validateTier(String tier) {
        if (!TIER_UPPER.equals(tier) && !TIER_LOWER.equals(tier)) {
            throw new IllegalArgumentException("tier 只能为 UPPER 或 LOWER");
        }
        return tier;
    }

    private static String validateStatus(String status) {
        if (!USER_ACTIVE.equals(status) && !USER_DISABLED.equals(status)) {
            throw new IllegalArgumentException("status 只能为 ACTIVE 或 DISABLED");
        }
        return status;
    }

    private static boolean toBoolean(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() == 1;
        }
        return "1".equals(String.valueOf(value)) || "true".equalsIgnoreCase(String.valueOf(value));
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    public record Summary(
            long userCount,
            Map<String, Long> tierCounts,
            long pendingApprovals,
            long documentCount,
            long taskCount,
            long auditCount) {
    }

    public record UserItem(
            Long userId,
            String username,
            String realName,
            Long deptId,
            String status,
            List<String> roles,
            String tier,
            boolean isTopAdmin,
            LocalDateTime createdAt) {
    }

    public record CreatedUser(
            Long userId, String username, String tier, List<String> roles) {
    }

    public record ToggledStatus(Long userId, String status) {
    }

    public record AuditItem(
            Long id,
            Long operatorId,
            String action,
            String targetType,
            Long targetId,
            LocalDateTime createdAt) {
    }

    public record CreateUserRequest(
            String username, String password, String realName, String tier, Long deptId, String phone) {
    }

    public record StatusRequest(String status) {
    }
}
