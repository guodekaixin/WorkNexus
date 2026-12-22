package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.pipeline.task.TaskService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class TaskIntegrationTest {

    private static final String ITEMS_JSON =
            "[{\"key\":\"plan\",\"title\":\"提交计划\",\"description\":\"本周计划\","
                    + "\"sort\":1,\"due_at\":\"2020-01-01 00:00:00\"},"
                    + "{\"key\":\"report\",\"title\":\"提交周报\",\"description\":\"周五前\","
                    + "\"sort\":2,\"due_at\":\"2020-01-02 00:00:00\"}]";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TaskService taskService;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM task_receipt");
        jdbcTemplate.update("DELETE FROM task_assignment");
        jdbcTemplate.update("DELETE FROM task_item");
        jdbcTemplate.update("DELETE FROM task_book");
        jdbcTemplate.update("DELETE FROM task_template");
        jdbcTemplate.update("DELETE FROM notification");
        jdbcTemplate.update("DELETE FROM `user` WHERE username LIKE 'W5TEST_%'");
    }

    @Test
    void shouldPublishByPerson() {
        Long u1 = insertUser("W5TEST_P1", "张三", 9101L, 9201L);
        Long u2 = insertUser("W5TEST_P2", "李四", 9101L, 9202L);
        Long bookId = createBookWithTwoItems();

        TaskService.PublishResult result = taskService.publishBook(
                bookId, "BY_PERSON", List.of(u1, u2));

        assertEquals(2, result.targetUserCount());
        assertEquals(4, result.assignmentCount());
        assertEquals(4, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ?", bookId));
        assertEquals(2, count("SELECT COUNT(*) FROM notification WHERE type = 'TASK_PUBLISHED'"));
        assertEquals(2, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? "
                + "AND assignee_id = ?", bookId, u1));
        assertEquals("PUBLISHED", jdbcTemplate.queryForObject(
                "SELECT status FROM task_book WHERE id = ?", String.class, bookId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT published_at FROM task_book WHERE id = ?", Object.class, bookId));
    }

    @Test
    void shouldPublishByPosition() {
        Long u1 = insertUser("W5TEST_S1", "张三", 9101L, 9201L);
        insertUser("W5TEST_S2", "李四", 9101L, 9202L);
        Long u3 = insertUser("W5TEST_S3", "王五", 9102L, 9201L);
        insertUser("W5TEST_S4", "赵六", 9102L, 9203L);
        Long bookId = createBookWithTwoItems();

        TaskService.PublishResult result = taskService.publishBook(
                bookId, "BY_POSITION", List.of(9201L));

        assertEquals(2, result.targetUserCount());
        assertEquals(4, result.assignmentCount());
        assertEquals(4, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ?", bookId));
        assertEquals(2, count("SELECT COUNT(*) FROM notification WHERE type = 'TASK_PUBLISHED'"));
        assertEquals(2, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? "
                + "AND assignee_id = ?", bookId, u1));
        assertEquals(2, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? "
                + "AND assignee_id = ?", bookId, u3));
    }

    @Test
    void shouldPublishByDept() {
        Long u1 = insertUser("W5TEST_D1", "张三", 9101L, 9201L);
        Long u2 = insertUser("W5TEST_D2", "李四", 9101L, 9202L);
        insertUser("W5TEST_D3", "王五", 9102L, 9201L);
        Long bookId = createBookWithTwoItems();

        TaskService.PublishResult result = taskService.publishBook(
                bookId, "BY_DEPT", List.of(9101L));

        assertEquals(2, result.targetUserCount());
        assertEquals(4, result.assignmentCount());
        assertEquals(4, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ?", bookId));
        assertEquals(2, count("SELECT COUNT(*) FROM notification WHERE type = 'TASK_PUBLISHED'"));
        assertEquals(2, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? "
                + "AND assignee_id = ?", bookId, u1));
        assertEquals(2, count("SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? "
                + "AND assignee_id = ?", bookId, u2));
    }

    @Test
    void shouldComputeSummaryCompletionRateAndOverdue() {
        Long u1 = insertUser("W5TEST_C1", "张三", 9101L, 9201L);
        Long bookId = createBookWithTwoItems();
        taskService.publishBook(bookId, "BY_PERSON", List.of(u1));

        Long overdueAssignmentId = jdbcTemplate.queryForObject(
                "SELECT id FROM task_assignment WHERE task_book_id = ? AND item_key = 'plan'",
                Long.class, bookId);
        Long futureAssignmentId = jdbcTemplate.queryForObject(
                "SELECT id FROM task_assignment WHERE task_book_id = ? AND item_key = 'report'",
                Long.class, bookId);

        taskService.updateProgress(overdueAssignmentId, "DOING", 50);
        taskService.updateProgress(futureAssignmentId, "DONE", 100);
        Long receiptId = taskService.submitReceipt(
                futureAssignmentId, u1, "周报已提交", "[\"report.docx\"]");
        assertNotNull(receiptId);

        Map<String, Object> summary = taskService.summary(bookId);
        assertEquals(2, ((Number) summary.get("total")).intValue());
        assertEquals(1, ((Number) summary.get("doneCount")).intValue());
        assertEquals(0.5, ((Number) summary.get("completionRate")).doubleValue(), 1e-6);
        assertEquals(1, ((Number) summary.get("overdueCount")).intValue());
        @SuppressWarnings("unchecked")
        Map<Long, List<String>> receiptSummary =
                (Map<Long, List<String>>) summary.get("receiptSummary");
        assertEquals(List.of("周报已提交"), receiptSummary.get(u1));
        assertEquals("周报已提交", jdbcTemplate.queryForObject(
                "SELECT receipt_text FROM task_assignment WHERE id = ?",
                String.class, futureAssignmentId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT receipt_at FROM task_assignment WHERE id = ?",
                Object.class, futureAssignmentId));
        assertEquals(1, count("SELECT COUNT(*) FROM task_receipt WHERE assignment_id = ?",
                futureAssignmentId));

        assertThrows(IllegalArgumentException.class,
                () -> taskService.submitReceipt(futureAssignmentId, u1, "坏附件", "{not-array}"));
    }

    @Test
    void shouldGenerateWeeklyMarkdownReport() {
        Long u1 = insertUser("W5TEST_W1", "张三", 9101L, 9201L);
        Long bookId = createBookWithTwoItems();
        taskService.publishBook(bookId, "BY_PERSON", List.of(u1));
        Long assignmentId = jdbcTemplate.queryForObject(
                "SELECT id FROM task_assignment WHERE task_book_id = ? AND item_key = 'plan'",
                Long.class, bookId);
        taskService.updateProgress(assignmentId, "DONE", 100);
        taskService.submitReceipt(assignmentId, u1, "计划已完成", "[]");

        String report = taskService.weeklyReport(bookId);

        assertTrue(report.contains("# 任务书周报："));
        assertTrue(report.contains("周期：2026-12-21 ~ 2026-12-27"));
        assertTrue(report.contains("汇总：总数 2 / 完成数 1 / 完成率 50.00% / 逾期数 1"));
        assertTrue(report.contains("| 责任人 | 任务 | 状态 | 进度 | 回执 |"));
        assertTrue(report.contains("| 张三 | 提交计划 | DONE | 100% | 计划已完成 |"));
        assertTrue(report.contains("| 张三 | 提交周报 | TODO | 0% | - |"));
    }

    @Test
    void shouldRejectDuplicatePublishWithoutDuplicates() {
        Long u1 = insertUser("W5TEST_R1", "张三", 9101L, 9201L);
        Long bookId = createBookWithTwoItems();
        taskService.publishBook(bookId, "BY_PERSON", List.of(u1));
        int assignmentsBefore = count(
                "SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ?", bookId);
        int notificationsBefore = count(
                "SELECT COUNT(*) FROM notification WHERE type = 'TASK_PUBLISHED'");
        assertEquals(2, assignmentsBefore);
        assertEquals(1, notificationsBefore);

        assertThrows(IllegalArgumentException.class,
                () -> taskService.publishBook(bookId, "BY_PERSON", List.of(u1)));

        assertEquals(assignmentsBefore, count(
                "SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ?", bookId));
        assertEquals(notificationsBefore, count(
                "SELECT COUNT(*) FROM notification WHERE type = 'TASK_PUBLISHED'"));
    }

    @Test
    void shouldRejectInvalidStatusModeAndTemplateJson() {
        Long u1 = insertUser("W5TEST_I1", "张三", 9101L, 9201L);
        Long templateId = taskService.createTemplate("W5模板", ITEMS_JSON, 9101L, 1L);
        assertNotNull(templateId);
        Long bookId = taskService.createBook(
                templateId, "W5任务书", "2026-12-21", "2026-12-27", 9101L, 1L);

        assertThrows(IllegalArgumentException.class,
                () -> taskService.publishBook(bookId, "BY_UNKNOWN", List.of(u1)));
        assertEquals("DRAFT", jdbcTemplate.queryForObject(
                "SELECT status FROM task_book WHERE id = ?", String.class, bookId));

        taskService.publishBook(bookId, "BY_PERSON", List.of(u1));
        Long assignmentId = jdbcTemplate.queryForObject(
                "SELECT id FROM task_assignment WHERE task_book_id = ? LIMIT 1",
                Long.class, bookId);
        assertThrows(IllegalArgumentException.class,
                () -> taskService.updateProgress(assignmentId, "INVALID", 10));
        assertThrows(IllegalArgumentException.class,
                () -> taskService.updateProgress(assignmentId, "DOING", -1));
        assertThrows(IllegalArgumentException.class,
                () -> taskService.updateProgress(assignmentId, "DOING", 101));

        assertThrows(IllegalArgumentException.class,
                () -> taskService.createTemplate("W5坏模板", "{\"not\":\"array\"}", 9101L, 1L));
        assertThrows(IllegalArgumentException.class,
                () -> taskService.createTemplate("W5坏模板", "{bad-json", 9101L, 1L));
    }

    private Long createBookWithTwoItems() {
        Long templateId = taskService.createTemplate("W5周报模板", ITEMS_JSON, 9101L, 1L);
        return taskService.createBook(
                templateId, "W5任务书", "2026-12-21", "2026-12-27", 9101L, 1L);
    }

    private Long insertUser(String username, String realName, Long deptId, Long positionId) {
        jdbcTemplate.update(
                "INSERT INTO `user` (username, real_name, dept_id, position_id, status, created_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', NOW())",
                username, realName, deptId, positionId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM `user` WHERE username = ?", Long.class, username);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
