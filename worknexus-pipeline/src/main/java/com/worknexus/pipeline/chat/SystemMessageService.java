package com.worknexus.pipeline.chat;

import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 业务状态变更自动写入 SYSTEM 会话消息：按 TASK/REVIEW 绑定会话落库，失败只记录日志不阻断主链路。
 */
@Service
public class SystemMessageService {

    private static final Logger log = LoggerFactory.getLogger(SystemMessageService.class);
    private static final Set<String> ALLOWED_TYPES = Set.of("TASK", "DOC", "REVIEW");

    private final JdbcTemplate jdbcTemplate;
    private final ConversationService conversationService;

    public SystemMessageService(
            JdbcTemplate jdbcTemplate, ConversationService conversationService) {
        this.jdbcTemplate = jdbcTemplate;
        this.conversationService = conversationService;
    }

    public void post(String type, Long refId, String content) {
        try {
            if (type == null || !ALLOWED_TYPES.contains(type)) {
                log.warn("system message post skipped, type={}, refId={}", type, refId);
                return;
            }
            Long conversationId = conversationService.createOrJoin(
                    type, refId, 0L, "SYSTEM-" + type + "-" + refId);
            addBusinessMembers(type, refId, conversationId);
            jdbcTemplate.update(
                    "INSERT INTO message (conversation_id, sender_id, content, msg_type, "
                            + "file_asset_id, created_at) VALUES (?, NULL, ?, 'SYSTEM', NULL, NOW())",
                    conversationId, content);
        } catch (RuntimeException e) {
            log.warn("system message post failed, type={}, refId={}", type, refId, e);
        }
    }

    private void addBusinessMembers(String type, Long refId, Long conversationId) {
        if (refId == null) {
            return;
        }
        List<Long> userIds = switch (type) {
            case "TASK" -> taskMemberIds(refId);
            case "REVIEW" -> reviewMemberIds(refId);
            default -> List.of();
        };
        for (Long userId : userIds) {
            if (userId == null) {
                continue;
            }
            jdbcTemplate.update(
                    "INSERT IGNORE INTO conversation_member "
                            + "(conversation_id, user_id, role, last_read_msg_id) "
                            + "VALUES (?, ?, 'MEMBER', 0)",
                    conversationId, userId);
        }
    }

    private List<Long> taskMemberIds(Long refId) {
        List<Long> assignees = jdbcTemplate.queryForList(
                "SELECT DISTINCT assignee_id FROM task_assignment "
                        + "WHERE task_book_id = ? AND assignee_id IS NOT NULL",
                Long.class, refId);
        if (!assignees.isEmpty()) {
            return assignees;
        }
        return jdbcTemplate.queryForList(
                "SELECT DISTINCT fa.uploader_id FROM file_asset fa "
                        + "JOIN document d ON d.file_asset_id = fa.id "
                        + "JOIN data_record dr ON dr.document_id = d.id "
                        + "JOIN process_task pt ON pt.data_record_id = dr.id "
                        + "WHERE pt.id = ? AND fa.uploader_id IS NOT NULL",
                Long.class, refId);
    }

    private List<Long> reviewMemberIds(Long refId) {
        return jdbcTemplate.queryForList(
                "SELECT assignee_id FROM review_queue "
                        + "WHERE id = ? AND assignee_id IS NOT NULL",
                Long.class, refId);
    }
}
