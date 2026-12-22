package com.worknexus.pipeline.chat;

import com.worknexus.infra.files.FileAssetService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 对象绑定会话服务：创建/加入会话、追加消息并推送、未读列表、按游标增量拉取与已读推进。
 */
@Service
public class ConversationService {

    private static final Set<String> CONVERSATION_TYPES = Set.of("TASK", "DOC", "REVIEW", "DIRECT");
    private static final Set<String> MESSAGE_TYPES = Set.of("TEXT", "FILE", "SYSTEM");
    private static final String ROLE_OWNER = "OWNER";
    private static final String ROLE_MEMBER = "MEMBER";

    private final JdbcTemplate jdbcTemplate;
    private final ConversationPushHub pushHub;
    private final FileAssetService fileAssetService;

    public ConversationService(
            JdbcTemplate jdbcTemplate,
            ConversationPushHub pushHub,
            FileAssetService fileAssetService) {
        this.jdbcTemplate = jdbcTemplate;
        this.pushHub = pushHub;
        this.fileAssetService = fileAssetService;
    }

    @Transactional
    public Long createOrJoin(String type, Long refId, Long userId, String title) {
        if (type == null || !CONVERSATION_TYPES.contains(type)) {
            throw new IllegalArgumentException(
                    "type must be one of TASK/DOC/REVIEW/DIRECT: " + type);
        }
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        List<Long> existing = jdbcTemplate.query(
                "SELECT id FROM conversation WHERE type = ? AND ref_id <=> ? ORDER BY id LIMIT 1",
                (rs, rowNum) -> rs.getObject("id", Long.class),
                type, refId);
        if (!existing.isEmpty()) {
            Long conversationId = existing.get(0);
            jdbcTemplate.update(
                    "INSERT IGNORE INTO conversation_member "
                            + "(conversation_id, user_id, role, last_read_msg_id) "
                            + "VALUES (?, ?, ?, 0)",
                    conversationId, userId, ROLE_MEMBER);
            return conversationId;
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO conversation (type, ref_id, title, last_msg_at) "
                            + "VALUES (?, ?, ?, NULL)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, type);
            if (refId == null) {
                ps.setNull(2, Types.BIGINT);
            } else {
                ps.setLong(2, refId);
            }
            ps.setString(3, title);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("failed to obtain conversation id");
        }
        Long conversationId = key.longValue();
        jdbcTemplate.update(
                "INSERT INTO conversation_member "
                        + "(conversation_id, user_id, role, last_read_msg_id) "
                        + "VALUES (?, ?, ?, 0)",
                conversationId, userId, ROLE_OWNER);
        return conversationId;
    }

    @Transactional
    public Long appendMessage(
            Long conversationId, Long senderId, String content, String msgType, Long fileAssetId) {
        if (conversationId == null) {
            throw new IllegalArgumentException("conversationId must not be null");
        }
        if (msgType == null || !MESSAGE_TYPES.contains(msgType)) {
            throw new IllegalArgumentException(
                    "msgType must be one of TEXT/FILE/SYSTEM: " + msgType);
        }
        String fileUrl = null;
        if ("FILE".equals(msgType)) {
            fileAssetService.requireFileAsset(fileAssetId);
            fileAssetService.auditFileAccess(senderId, fileAssetId, "FILE_ATTACH");
            fileUrl = fileAssetService.presignedUrl(fileAssetId, 300);
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO message (conversation_id, sender_id, content, msg_type, "
                            + "file_asset_id, created_at) VALUES (?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, conversationId);
            if (senderId == null) {
                ps.setNull(2, Types.BIGINT);
            } else {
                ps.setLong(2, senderId);
            }
            ps.setString(3, content);
            ps.setString(4, msgType);
            if (fileAssetId == null) {
                ps.setNull(5, Types.BIGINT);
            } else {
                ps.setLong(5, fileAssetId);
            }
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("failed to obtain message id");
        }
        Long messageId = key.longValue();

        jdbcTemplate.update(
                "UPDATE conversation SET last_msg_at = NOW() WHERE id = ?", conversationId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageId", messageId);
        payload.put("conversationId", conversationId);
        payload.put("senderId", senderId);
        payload.put("content", content);
        payload.put("msgType", msgType);
        payload.put("fileAssetId", fileAssetId);
        if (fileUrl != null) {
            payload.put("fileUrl", fileUrl);
        }
        pushHub.publish(conversationId, payload);

        return messageId;
    }

    public List<ConversationSummary> listMine(Long userId) {
        return jdbcTemplate.query(
                "SELECT c.id, c.type, c.ref_id, c.title, c.last_msg_at, "
                        + "(SELECT COUNT(*) FROM message msg "
                        + "WHERE msg.conversation_id = c.id "
                        + "AND msg.id > COALESCE(m.last_read_msg_id, 0)) AS unread_count "
                        + "FROM conversation c "
                        + "JOIN conversation_member m ON m.conversation_id = c.id "
                        + "WHERE m.user_id = ? ORDER BY c.id",
                (rs, rowNum) -> new ConversationSummary(
                        rs.getObject("id", Long.class),
                        rs.getString("type"),
                        rs.getObject("ref_id", Long.class),
                        rs.getString("title"),
                        toLocalDateTime(rs.getTimestamp("last_msg_at")),
                        rs.getLong("unread_count")),
                userId);
    }

    @Transactional
    public List<MessageItem> messagesAfter(Long conversationId, Long userId, Long afterMsgId) {
        if (conversationId == null) {
            throw new IllegalArgumentException("conversationId must not be null");
        }
        long after = afterMsgId == null ? 0L : afterMsgId;
        List<MessageItem> messages = jdbcTemplate.query(
                "SELECT id, conversation_id, sender_id, content, msg_type, file_asset_id, "
                        + "created_at FROM message WHERE conversation_id = ? AND id > ? "
                        + "ORDER BY id",
                (rs, rowNum) -> {
                    Long fileAssetId = rs.getObject("file_asset_id", Long.class);
                    String msgType = rs.getString("msg_type");
                    String fileUrl = "FILE".equals(msgType) && fileAssetId != null
                            ? fileAssetService.presignedUrl(fileAssetId, 300)
                            : null;
                    return new MessageItem(
                            rs.getObject("id", Long.class),
                            rs.getObject("conversation_id", Long.class),
                            rs.getObject("sender_id", Long.class),
                            rs.getString("content"),
                            msgType,
                            fileAssetId,
                            toLocalDateTime(rs.getTimestamp("created_at")),
                            fileUrl);
                },
                conversationId, after);
        if (!messages.isEmpty()) {
            Long maxId = messages.get(messages.size() - 1).id();
            markRead(conversationId, userId, maxId);
        }
        return messages;
    }

    @Transactional
    public void markRead(Long conversationId, Long userId, Long msgId) {
        if (conversationId == null || userId == null || msgId == null) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE conversation_member SET last_read_msg_id = "
                        + "GREATEST(COALESCE(last_read_msg_id, 0), ?) "
                        + "WHERE conversation_id = ? AND user_id = ?",
                msgId, conversationId, userId);
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    public record ConversationSummary(
            Long id,
            String type,
            Long refId,
            String title,
            LocalDateTime lastMsgAt,
            long unreadCount) {
    }

    public record MessageItem(
            Long id,
            Long conversationId,
            Long senderId,
            String content,
            String msgType,
            Long fileAssetId,
            LocalDateTime createdAt,
            String fileUrl) {
    }
}
