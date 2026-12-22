package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.review.ReviewController;
import com.worknexus.api.task.TaskController;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class SystemMessageIntegrationTest {

    private static final String ITEMS_JSON =
            "[{\"key\":\"plan\",\"title\":\"提交计划\",\"description\":\"本周计划\","
                    + "\"sort\":1,\"due_at\":\"2026-12-21 00:00:00\"}]";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @Autowired
    private TaskController taskController;

    @Autowired
    private ReviewController reviewController;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private SystemMessageService systemMessageService;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM message");
        jdbcTemplate.update("DELETE FROM conversation_member");
        jdbcTemplate.update("DELETE FROM conversation");
        jdbcTemplate.update("DELETE FROM notification");
        jdbcTemplate.update("DELETE FROM task_receipt");
        jdbcTemplate.update("DELETE FROM task_assignment");
        jdbcTemplate.update("DELETE FROM task_book");
        jdbcTemplate.update("DELETE FROM task_template");
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM eval_dataset");
        jdbcTemplate.update("DELETE FROM experience_case");
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM archive_record");
        jdbcTemplate.update("DELETE FROM process_task");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM category");
    }

    @Test
    void shouldPostSystemMessageWhenPipelineDone() {
        String traceId = UUID.randomUUID().toString();
        String payload = "{\"doc_type\":\"周报表\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                300L, 400L, "system-pipeline.docx", "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, payload, traceId);
        ImportResult imported = importService.importDocument(req);

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);

        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        List<String> contents = jdbcTemplate.queryForList(
                "SELECT m.content FROM message m "
                        + "JOIN conversation c ON m.conversation_id = c.id "
                        + "WHERE c.type = 'TASK' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                String.class, taskId);
        assertEquals(1, contents.size());
        assertTrue(contents.get(0).contains("重构完成"), "content=" + contents.get(0));

        Long conversationId = jdbcTemplate.queryForObject(
                "SELECT c.id FROM conversation c "
                        + "JOIN message m ON m.conversation_id = c.id "
                        + "WHERE c.type = 'TASK' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                Long.class, taskId);
        List<ConversationService.MessageItem> items =
                conversationService.messagesAfter(conversationId, 0L, 0L);
        assertEquals(1, items.size());
        assertEquals("SYSTEM", items.get(0).msgType());
        assertEquals(contents.get(0), items.get(0).content());
    }

    @Test
    void shouldPostSystemMessageWhenTaskBookPublished() {
        Long templateId = (Long) taskController.createTemplate(
                new TaskController.CreateTemplateRequest(
                        "W7系统消息模板", ITEMS_JSON, 9101L, 1L)).get("id");
        Long bookId = (Long) taskController.createBook(
                new TaskController.CreateBookRequest(
                        templateId, "W7任务书", "2026-12-21", "2026-12-27", 9101L, 1L)).get("bookId");

        taskController.publishBook(
                bookId, new TaskController.PublishRequest("BY_PERSON", List.of(103L)));

        List<String> contents = jdbcTemplate.queryForList(
                "SELECT m.content FROM message m "
                        + "JOIN conversation c ON m.conversation_id = c.id "
                        + "WHERE c.type = 'TASK' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                String.class, bookId);
        assertEquals(1, contents.size());
        assertTrue(contents.get(0).contains("任务发布"), "content=" + contents.get(0));
        assertEquals("TASK", jdbcTemplate.queryForObject(
                "SELECT c.type FROM conversation c "
                        + "JOIN message m ON m.conversation_id = c.id "
                        + "WHERE c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                String.class, bookId));
        assertEquals(bookId, jdbcTemplate.queryForObject(
                "SELECT c.ref_id FROM conversation c "
                        + "JOIN message m ON m.conversation_id = c.id "
                        + "WHERE c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                Long.class, bookId));

        Long conversationId = jdbcTemplate.queryForObject(
                "SELECT c.id FROM conversation c "
                        + "JOIN message m ON m.conversation_id = c.id "
                        + "WHERE c.type = 'TASK' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                Long.class, bookId);
        assertTrue(conversationService.listMine(103L).stream()
                        .anyMatch(c -> conversationId.equals(c.id())),
                "assignee 103 should see the SYSTEM conversation");
        List<ConversationService.MessageItem> assigneeItems =
                conversationService.messagesAfter(conversationId, 103L, 0L);
        assertEquals(1, assigneeItems.size());
        assertEquals("SYSTEM", assigneeItems.get(0).msgType());
    }

    @Test
    void shouldPostSystemMessageWhenReviewSubmittedAndApproved() {
        Long documentId = insertDocument();
        Long reviewId = insertReview(documentId);
        reviewController.submit(reviewId,
                new ReviewController.SubmitRequest("{\"doc_type\":\"周报表\"}", 1L, null));

        List<String> submitted = jdbcTemplate.queryForList(
                "SELECT m.content FROM message m "
                        + "JOIN conversation c ON m.conversation_id = c.id "
                        + "WHERE c.type = 'REVIEW' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                String.class, reviewId);
        assertEquals(1, submitted.size());
        assertTrue(submitted.get(0).contains("复核结果"), "content=" + submitted.get(0));
        Long reviewConversationId = jdbcTemplate.queryForObject(
                "SELECT c.id FROM conversation c "
                        + "JOIN message m ON m.conversation_id = c.id "
                        + "WHERE c.type = 'REVIEW' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                Long.class, reviewId);
        assertTrue(conversationService.listMine(103L).stream()
                        .anyMatch(c -> reviewConversationId.equals(c.id())),
                "review assignee 103 should see the SYSTEM conversation");
        assertEquals(1, conversationService.messagesAfter(reviewConversationId, 103L, 0L).size());

        Long documentId2 = insertDocument();
        Long approveReviewId = insertReview(documentId2);
        reviewController.approveAgent(approveReviewId);

        assertEquals("APPROVED", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE id = ?", String.class, approveReviewId));
        List<String> approved = jdbcTemplate.queryForList(
                "SELECT m.content FROM message m "
                        + "JOIN conversation c ON m.conversation_id = c.id "
                        + "WHERE c.type = 'REVIEW' AND c.ref_id = ? AND m.msg_type = 'SYSTEM'",
                String.class, approveReviewId);
        assertEquals(1, approved.size());
        assertTrue(approved.get(0).contains("复核结果"), "content=" + approved.get(0));
        assertTrue(approved.get(0).contains("已批准 Agent 建议"), "content=" + approved.get(0));
    }

    @Test
    void shouldSilentlyIgnoreUnsupportedType() {
        long conversationsBefore = count("conversation");
        long messagesBefore = count("message");

        systemMessageService.post("BAD", 1L, "x");

        assertEquals(conversationsBefore, count("conversation"));
        assertEquals(messagesBefore, count("message"));
    }

    private Long insertDocument() {
        jdbcTemplate.update(
                "INSERT INTO document (workspace_id, doc_type, title, status, created_at) "
                        + "VALUES (1, '周报表', 'review-system.docx', 'PROCESSING', NOW())");
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM document", Long.class);
    }

    private Long insertReview(Long documentId) {
        jdbcTemplate.update(
                "INSERT INTO review_queue (document_id, data_record_id, reason, assignee_id, "
                        + "status, created_at) "
                        + "VALUES (?, NULL, 'CLASSIFY_UNCERTAIN', 103, 'PENDING', NOW())",
                documentId);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM review_queue", Long.class);
    }

    private long count(String table) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0L : value;
    }
}
