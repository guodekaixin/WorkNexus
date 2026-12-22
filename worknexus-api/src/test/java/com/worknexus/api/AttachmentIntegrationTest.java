package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.chat.ChatController;
import com.worknexus.api.files.FileController;
import com.worknexus.api.task.TaskController;
import com.worknexus.common.TraceContext;
import com.worknexus.infra.storage.StorageService;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.task.TaskService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class AttachmentIntegrationTest {

    private static final long WORKSPACE_ID = 99004L;
    private static final String ITEMS_JSON =
            "[{\"key\":\"plan\",\"title\":\"提交计划\",\"description\":\"本周计划\","
                    + "\"sort\":1,\"due_at\":\"2026-12-27 00:00:00\"}]";
    private static final byte[] PNG_BYTES = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        'W', '7', '-', '4', '-', 'p', 'n', 'g'
    };

    @Autowired
    private FileController fileController;

    @Autowired
    private TaskController taskController;

    @Autowired
    private ChatController chatController;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private StorageService storageService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanTables() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM task_receipt");
        jdbcTemplate.update("DELETE FROM task_assignment");
        jdbcTemplate.update("DELETE FROM task_book");
        jdbcTemplate.update("DELETE FROM task_template");
        jdbcTemplate.update("DELETE FROM message");
        jdbcTemplate.update("DELETE FROM conversation_member");
        jdbcTemplate.update("DELETE FROM conversation");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM workspace WHERE id = ?", WORKSPACE_ID);
        jdbcTemplate.update(
                "INSERT INTO workspace (id, type, owner_id, dept_id, name, quota_bytes) "
                        + "VALUES (?, 'DOC', 101, 1, 'Attachment Test', 1073741824)",
                WORKSPACE_ID);
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
    }

    @Test
    void shouldBindFileMessageReturnUrlAndAudit() {
        Long fileAssetId = uploadPng();
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM file_asset WHERE id = ?", String.class, fileAssetId);
        Long conversationId =
                conversationService.createOrJoin("DIRECT", WORKSPACE_ID, 101L, "附件会话");

        Map<String, Object> response = chatController.appendMessage(
                conversationId,
                new ChatController.SendMessageRequest(101L, "pic.png", "FILE", fileAssetId));

        assertEquals(fileAssetId, ((Number) response.get("fileAssetId")).longValue());
        String returnedUrl = (String) response.get("fileUrl");
        assertNotNull(returnedUrl);
        assertTrue(!returnedUrl.isBlank());

        List<ConversationService.MessageItem> messages =
                conversationService.messagesAfter(conversationId, 101L, 0L);
        assertEquals(1, messages.size());
        ConversationService.MessageItem item = messages.get(0);
        assertEquals("pic.png", item.content());
        assertEquals(fileAssetId, item.fileAssetId());
        assertNotNull(item.fileUrl());
        assertEquals(storageService.presignedGetUrl(objectKey, 300), item.fileUrl());
        assertTrue(storageService.exists(objectKey));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action = 'FILE_ATTACH' "
                + "AND operator_id = 101 AND target_type = 'FILE' AND target_id = ?", fileAssetId));
    }

    @Test
    void shouldRejectFileMessageWithMissingOrNullFileAssetId() {
        uploadPng();
        Long conversationId =
                conversationService.createOrJoin("DIRECT", WORKSPACE_ID, 101L, "非法附件会话");

        assertThrows(IllegalArgumentException.class, () -> chatController.appendMessage(
                conversationId,
                new ChatController.SendMessageRequest(101L, "bad.png", "FILE", 99999L)));
        assertThrows(IllegalArgumentException.class, () -> chatController.appendMessage(
                conversationId,
                new ChatController.SendMessageRequest(101L, "bad.png", "FILE", null)));
        assertEquals(0, count("SELECT COUNT(*) FROM message"));
    }

    @Test
    void shouldValidateAndAuditReceiptAttachments() {
        Long fileAssetId = uploadPng();
        Long templateId = ((Number) taskController.createTemplate(
                new TaskController.CreateTemplateRequest(
                        "W7附件模板", ITEMS_JSON, 103L, 101L)).get("id")).longValue();
        Long bookId = ((Number) taskController.createBook(
                new TaskController.CreateBookRequest(
                        templateId, "W7附件任务书", "2026-12-21", "2026-12-27",
                        103L, 101L)).get("bookId")).longValue();
        taskController.publishBook(
                bookId, new TaskController.PublishRequest("BY_PERSON", List.of(103L)));
        Long assignmentId = jdbcTemplate.queryForObject(
                "SELECT id FROM task_assignment WHERE task_book_id = ? LIMIT 1",
                Long.class, bookId);

        String attachmentsJson = "[{\"fileAssetId\":" + fileAssetId + "},\"legacy.docx\"]";
        Map<String, Object> receiptResponse = taskController.submitReceipt(
                assignmentId,
                new TaskController.ReceiptRequest(103L, "附件回执", attachmentsJson));
        assertNotNull(receiptResponse.get("receiptId"));
        String storedAttachments = jdbcTemplate.queryForObject(
                "SELECT attachments FROM task_receipt WHERE id = ?",
                String.class, ((Number) receiptResponse.get("receiptId")).longValue());
        ObjectMapper objectMapper = new ObjectMapper();
        assertEquals(
                objectMapper.readValue(attachmentsJson, Object.class),
                objectMapper.readValue(storedAttachments, Object.class));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action = 'FILE_ATTACH' "
                + "AND operator_id = 103 AND target_type = 'FILE' AND target_id = ?", fileAssetId));

        int receiptsBefore = count("SELECT COUNT(*) FROM task_receipt");
        assertThrows(IllegalArgumentException.class, () -> taskController.submitReceipt(
                assignmentId,
                new TaskController.ReceiptRequest(103L, "非法回执", "[99999]")));
        assertEquals(receiptsBefore, count("SELECT COUNT(*) FROM task_receipt"));
    }

    @Test
    void shouldAuditFileUrlReadWithUserAndTrace() {
        Long fileAssetId = uploadPng();
        TraceContext.set("t-attach-1");

        Map<String, Object> response = fileController.getUrl(fileAssetId, 300, 101L);

        assertNotNull(response.get("url"));
        assertEquals(List.of("t-attach-1"), jdbcTemplate.query(
                "SELECT trace_id FROM audit_log WHERE action = 'FILE_URL_READ' "
                        + "AND operator_id = 101 AND target_type = 'FILE' AND target_id = ?",
                (rs, rowNum) -> rs.getString(1),
                fileAssetId));
        assertEquals(TraceContext.current(), jdbcTemplate.queryForObject(
                "SELECT trace_id FROM audit_log WHERE action = 'FILE_URL_READ' "
                        + "AND target_id = ?",
                String.class, fileAssetId));
    }

    private Long uploadPng() {
        MockMultipartFile file =
                new MockMultipartFile("file", "pic.png", "image/png", PNG_BYTES);
        Map<String, Object> uploaded = fileController.upload(file, WORKSPACE_ID, 101L);
        Object fileAssetId = uploaded.get("fileAssetId");
        assertNotNull(fileAssetId);
        return ((Number) fileAssetId).longValue();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
