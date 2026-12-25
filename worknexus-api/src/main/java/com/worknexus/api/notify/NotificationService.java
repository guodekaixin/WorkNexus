package com.worknexus.api.notify;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 通知中心服务：未读数、分页列表、单条/全部已读与写入。
 *
 * <p>payload 以字符串形式读写 JSON 列；读取时解析为原始 JSON 结构返回，避免二次转义。
 */
@Service
public class NotificationService {

    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NotificationService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long unreadCount(Long userId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE user_id = ? AND read_flag = 0",
                Long.class,
                userId);
        return count == null ? 0L : count;
    }

    public List<NotificationItem> list(Long userId, boolean unreadOnly, int page, int size) {
        int safePage = page < 1 ? DEFAULT_PAGE : page;
        int safeSize = size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        long offset = (long) (safePage - 1) * safeSize;
        String filter = unreadOnly ? " AND read_flag = 0" : "";
        return jdbcTemplate.query(
                "SELECT id, type, title, payload, read_flag, created_at FROM notification "
                        + "WHERE user_id = ?" + filter + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> {
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    return new NotificationItem(
                            rs.getLong("id"),
                            rs.getString("type"),
                            rs.getString("title"),
                            parsePayload(rs.getString("payload")),
                            rs.getInt("read_flag") == 1,
                            createdAt == null ? null : createdAt.toLocalDateTime());
                },
                userId,
                safeSize,
                offset);
    }

    public long total(Long userId, boolean unreadOnly) {
        String filter = unreadOnly ? " AND read_flag = 0" : "";
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE user_id = ?" + filter,
                Long.class,
                userId);
        return count == null ? 0L : count;
    }

    public boolean markRead(Long userId, Long notificationId) {
        if (userId == null || notificationId == null) {
            return false;
        }
        Integer owned = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE id = ? AND user_id = ?",
                Integer.class,
                notificationId,
                userId);
        if (owned == null || owned == 0) {
            return false;
        }
        jdbcTemplate.update(
                "UPDATE notification SET read_flag = 1 WHERE id = ? AND user_id = ?",
                notificationId,
                userId);
        return true;
    }

    public int markAllRead(Long userId) {
        if (userId == null) {
            return 0;
        }
        return jdbcTemplate.update(
                "UPDATE notification SET read_flag = 1 WHERE user_id = ? AND read_flag = 0",
                userId);
    }

    public void insert(Long userId, String type, String title, String payloadJson) {
        String safePayload = payloadJson == null ? "null" : payloadJson;
        jdbcTemplate.update(
                "INSERT INTO notification (user_id, type, title, payload, read_flag, created_at) "
                        + "VALUES (?, ?, ?, ?, 0, NOW())",
                userId,
                type,
                title,
                safePayload);
    }

    private Object parsePayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(payload, Object.class);
        } catch (Exception ex) {
            return payload;
        }
    }

    public record NotificationItem(
            Long id,
            String type,
            String title,
            Object payload,
            boolean read,
            LocalDateTime createdAt) {
    }
}
