package com.worknexus.api.me;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.RbacService;
import com.worknexus.api.common.PhoneCipher;
import com.worknexus.common.TraceContext;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 个人空间服务：本人资料、手机号解密、谁看过我的信息、我的待办。
 */
@Service
public class MeService {

    private final JdbcTemplate jdbcTemplate;
    private final PhoneCipher phoneCipher;

    public MeService(JdbcTemplate jdbcTemplate, PhoneCipher phoneCipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.phoneCipher = phoneCipher;
    }

    public Profile profile(Long userId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT u.id, u.username, u.real_name, u.dept_id, u.email, "
                        + "u.phone, u.phone_cipher, d.name AS dept_name "
                        + "FROM `user` u LEFT JOIN dept d ON d.id = u.dept_id WHERE u.id = ?",
                userId);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        String phoneMasked = asString(row.get("phone"));
        if (phoneMasked == null || phoneMasked.isBlank()) {
            byte[] cipher = (byte[]) row.get("phone_cipher");
            phoneMasked = PhoneCipher.mask(phoneCipher.decrypt(cipher));
        }
        return new Profile(
                toLong(row.get("id")),
                asString(row.get("username")),
                asString(row.get("real_name")),
                RbacService.tierOf(rolesOf(userId)),
                toLong(row.get("dept_id")),
                asString(row.get("dept_name")),
                phoneMasked,
                asString(row.get("email")),
                rolesOf(userId));
    }

    public String fullPhone(Long userId) {
        byte[] cipher = jdbcTemplate.queryForObject(
                "SELECT phone_cipher FROM `user` WHERE id = ?", byte[].class, userId);
        String phone = phoneCipher.decrypt(cipher);
        recordAudit(
                userId,
                "PHONE_DECRYPT",
                "USER",
                userId,
                "SELF",
                "个人中心查看本人完整手机号",
                TraceContext.current());
        return phone;
    }

    public List<ProfileViewItem> profileViews(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return jdbcTemplate.query(
                "SELECT a.id, a.operator_id, u.username AS viewer_name, a.created_at, "
                        + "a.purpose, a.data_scope FROM audit_log a "
                        + "LEFT JOIN `user` u ON u.id = a.operator_id "
                        + "WHERE a.action = 'CROSS_SCOPE_READ' AND a.target_type = 'USER' "
                        + "AND a.target_id = ? ORDER BY a.id DESC LIMIT ?",
                (rs, rowNum) -> {
                    Timestamp ts = rs.getTimestamp("created_at");
                    return new ProfileViewItem(
                            rs.getLong("id"),
                            rs.getLong("operator_id"),
                            rs.getString("viewer_name"),
                            tierOfUser(rs.getLong("operator_id")),
                            ts == null ? null : ts.toLocalDateTime(),
                            rs.getString("purpose"),
                            rs.getString("data_scope"));
                },
                userId,
                safeLimit);
    }

    public MyTasks tasks(Long userId) {
        List<TaskItem> items = jdbcTemplate.query(
                "SELECT a.id, a.task_book_id, b.title AS book_title, a.item_key, "
                        + "a.title, a.description, a.due_at, a.status, a.progress, "
                        + "a.receipt_text, a.receipt_at "
                        + "FROM task_assignment a LEFT JOIN task_book b ON b.id = a.task_book_id "
                        + "WHERE a.assignee_id = ? "
                        + "ORDER BY CASE WHEN a.status = 'DONE' THEN 1 ELSE 0 END, "
                        + "a.due_at IS NULL, a.due_at, a.id DESC",
                (rs, rowNum) -> {
                    Timestamp dueAt = rs.getTimestamp("due_at");
                    Timestamp receiptAt = rs.getTimestamp("receipt_at");
                    String status = rs.getString("status");
                    boolean overdue = !"DONE".equals(status)
                            && dueAt != null && dueAt.toLocalDateTime().isBefore(LocalDateTime.now());
                    return new TaskItem(
                            rs.getLong("id"),
                            toLong(rs.getObject("task_book_id")),
                            rs.getString("book_title"),
                            rs.getString("item_key"),
                            rs.getString("title"),
                            rs.getString("description"),
                            dueAt == null ? null : dueAt.toLocalDateTime(),
                            status,
                            rs.getInt("progress"),
                            rs.getString("receipt_text"),
                            receiptAt == null ? null : receiptAt.toLocalDateTime(),
                            overdue,
                            null);
                },
                userId);
        int todo = 0, doing = 0, done = 0, blocked = 0, overdue = 0;
        for (TaskItem item : items) {
            if (item.overdue()) overdue++;
            switch (item.status() == null ? "TODO" : item.status()) {
                case "DOING" -> doing++;
                case "DONE" -> done++;
                case "BLOCKED" -> blocked++;
                default -> todo++;
            }
        }
        return new MyTasks(new TaskCounts(todo, doing, done, blocked, overdue), items);
    }

    public List<String> rolesOf(Long userId) {
        return jdbcTemplate.queryForList(
                "SELECT r.code FROM user_role ur JOIN `role` r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? ORDER BY r.code",
                String.class,
                userId);
    }

    private String tierOfUser(Long userId) {
        if (userId == null) {
            return null;
        }
        return RbacService.tierOf(rolesOf(userId));
    }

    public void recordAudit(
            Long operatorId, String action, String targetType, Long targetId,
            String dataScope, String purpose, String traceId) {
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                        + "data_scope, purpose, trace_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                operatorId,
                action,
                targetType,
                targetId,
                dataScope,
                purpose,
                traceId);
    }

    private static Long toLong(Object value) {
        if (value == null) return null;
        if (value instanceof Number num) return num.longValue();
        return Long.valueOf(value.toString());
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    public record Profile(
            Long userId,
            String username,
            String realName,
            String tier,
            Long deptId,
            String deptName,
            String phoneMasked,
            String email,
            List<String> roles) {
    }

    public record ProfileViewItem(
            Long id,
            Long viewerId,
            String viewerName,
            String viewerTier,
            LocalDateTime viewedAt,
            String purpose,
            String dataScope) {
    }

    public record TaskCounts(int todo, int doing, int done, int blocked, int overdue) {
    }

    public record MyTasks(TaskCounts counts, List<TaskItem> items) {
    }

    public record TaskItem(
            Long assignmentId,
            Long bookId,
            String bookTitle,
            String itemKey,
            String title,
            String description,
            LocalDateTime dueAt,
            String status,
            int progress,
            String receiptText,
            LocalDateTime receiptAt,
            boolean overdue,
            LocalDateTime createdAt) {
    }
}
