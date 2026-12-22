package com.worknexus.pipeline.task;

import com.worknexus.infra.files.FileAssetService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 任务书模板、任务书下发、回执、进度、完成率汇总与周报导出服务。
 */
@Service
public class TaskService {

    private static final Set<String> PUBLISH_MODES = Set.of("BY_PERSON", "BY_POSITION", "BY_DEPT");
    private static final Set<String> ASSIGNMENT_STATUSES = Set.of("TODO", "DOING", "DONE", "BLOCKED");
    private static final String BOOK_STATUS_DRAFT = "DRAFT";
    private static final String BOOK_STATUS_PUBLISHED = "PUBLISHED";

    private final JdbcTemplate jdbcTemplate;
    private final FileAssetService fileAssetService;
    private final SystemMessageService systemMessageService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TaskService(
            JdbcTemplate jdbcTemplate,
            FileAssetService fileAssetService,
            SystemMessageService systemMessageService) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileAssetService = fileAssetService;
        this.systemMessageService = systemMessageService;
    }

    @Transactional
    public Long createTemplate(String name, String itemsJson, Long deptId, Long createdBy) {
        requireJsonArray(itemsJson, "itemsJson");
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_template (name, items_json, dept_id, created_by) "
                            + "VALUES (?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, name);
            ps.setString(2, itemsJson);
            setNullableLong(ps, 3, deptId);
            setNullableLong(ps, 4, createdBy);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    @Transactional
    public Long createBook(
            Long templateId,
            String title,
            String periodStart,
            String periodEnd,
            Long deptId,
            Long creatorId) {
        if (templateId == null) {
            throw new IllegalArgumentException("templateId must not be null");
        }
        List<String> templateRows = jdbcTemplate.query(
                "SELECT items_json FROM task_template WHERE id = ?",
                (rs, rowNum) -> rs.getString(1),
                templateId);
        if (templateRows.isEmpty()) {
            throw new IllegalArgumentException("task_template not found: " + templateId);
        }
        String itemsJson = templateRows.get(0);
        List<Map<String, Object>> items = parseArrayOfObjects(itemsJson, "task_template.items_json");

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_book (template_id, title, period_start, period_end, "
                            + "dept_id, creator_id, status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, templateId);
            ps.setString(2, title);
            ps.setString(3, periodStart);
            ps.setString(4, periodEnd);
            setNullableLong(ps, 5, deptId);
            setNullableLong(ps, 6, creatorId);
            ps.setString(7, BOOK_STATUS_DRAFT);
            return ps;
        }, keyHolder);
        Long bookId = requireKey(keyHolder);

        for (int i = 0; i < items.size(); i++) {
            Map<String, Object> item = items.get(i);
            String itemKey = firstString(item, "item_key", "key");
            if (itemKey == null || itemKey.isBlank()) {
                itemKey = "item-" + (i + 1);
            }
            String itemTitle = firstString(item, "title");
            String description = firstString(item, "description", "desc", "描述模板");
            Integer sort = intValue(item.get("sort"), i + 1);
            String dueAt = firstString(item, "due_at", "dueAt");
            if (dueAt == null || dueAt.isBlank()) {
                dueAt = periodEnd;
            }
            final String finalDueAt = dueAt;
            jdbcTemplate.update(
                    "INSERT INTO task_item (task_book_id, item_key, title, description, sort, due_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?)",
                    bookId, itemKey, itemTitle, description, sort, finalDueAt);
        }
        return bookId;
    }

    @Transactional
    public PublishResult publishBook(Long bookId, String mode, List<Long> targetIds) {
        if (bookId == null) {
            throw new IllegalArgumentException("bookId must not be null");
        }
        if (mode == null || !PUBLISH_MODES.contains(mode)) {
            throw new IllegalArgumentException("invalid publish mode: " + mode);
        }
        List<Map<String, Object>> books = jdbcTemplate.query(
                "SELECT id, title, status FROM task_book WHERE id = ?",
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getObject("id", Long.class));
                    row.put("title", rs.getString("title"));
                    row.put("status", rs.getString("status"));
                    return row;
                },
                bookId);
        if (books.isEmpty()) {
            throw new IllegalArgumentException("task_book not found: " + bookId);
        }
        Map<String, Object> book = books.get(0);
        String status = (String) book.get("status");
        if (!BOOK_STATUS_DRAFT.equals(status)) {
            throw new IllegalArgumentException(
                    "task_book not in DRAFT status: " + bookId + " status=" + status);
        }

        List<Long> requestedTargets = targetIds == null ? List.of() : targetIds;
        List<Long> targetUsers = resolveTargetUsers(mode, requestedTargets);

        // 重复发布防重策略：先清理该 book 的旧 assignment 与对应通知，再重新生成。
        // 正常情况下上面的 DRAFT 状态校验会先拦截重复发布，这里作为幂等兜底。
        jdbcTemplate.update(
                "DELETE FROM task_receipt WHERE assignment_id IN "
                        + "(SELECT id FROM task_assignment WHERE task_book_id = ?)",
                bookId);
        jdbcTemplate.update("DELETE FROM task_assignment WHERE task_book_id = ?", bookId);
        jdbcTemplate.update(
                "DELETE FROM notification WHERE type = 'TASK_PUBLISHED' "
                        + "AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.bookId')) = ?",
                String.valueOf(bookId));

        List<TaskItemRow> items = jdbcTemplate.query(
                "SELECT id, item_key, title, description, due_at FROM task_item "
                        + "WHERE task_book_id = ? ORDER BY sort, id",
                (rs, rowNum) -> new TaskItemRow(
                        rs.getObject("id", Long.class),
                        rs.getString("item_key"),
                        rs.getString("title"),
                        rs.getString("description"),
                        rs.getObject("due_at")),
                bookId);

        String notificationPayload = objectMapper.writeValueAsString(Map.of(
                "bookId", bookId,
                "bookTitle", book.get("title") == null ? "" : book.get("title")));

        int assignmentCount = 0;
        for (Long userId : targetUsers) {
            for (TaskItemRow item : items) {
                jdbcTemplate.update(
                        "INSERT INTO task_assignment (task_book_id, item_key, assignee_id, title, "
                                + "description, due_at, status, progress) "
                                + "VALUES (?, ?, ?, ?, ?, ?, 'TODO', 0)",
                        bookId, item.itemKey(), userId, item.title(), item.description(),
                        item.dueAt());
                assignmentCount++;
            }
            jdbcTemplate.update(
                    "INSERT INTO notification (user_id, type, title, payload, read_flag, created_at) "
                            + "VALUES (?, 'TASK_PUBLISHED', '新任务书发布', ?, 0, NOW())",
                    userId, notificationPayload);
        }

        jdbcTemplate.update(
                "UPDATE task_book SET status = ?, published_at = NOW() WHERE id = ?",
                BOOK_STATUS_PUBLISHED, bookId);

        systemMessageService.post(
                "TASK", bookId,
                "任务发布：任务书 " + bookId + " 已发布给 " + targetUsers.size() + " 人");

        return new PublishResult(
                bookId, BOOK_STATUS_PUBLISHED, targetUsers.size(),
                assignmentCount, targetUsers.size());
    }

    @Transactional
    public Long submitReceipt(
            Long assignmentId, Long submitterId, String content, String attachmentsJson) {
        if (assignmentId == null) {
            throw new IllegalArgumentException("assignmentId must not be null");
        }
        requireJsonArray(attachmentsJson, "attachmentsJson");
        for (Long fileAssetId : fileAssetService.extractFileAssetIds(attachmentsJson)) {
            fileAssetService.requireFileAsset(fileAssetId);
            fileAssetService.auditFileAccess(submitterId, fileAssetId, "FILE_ATTACH");
        }
        Integer exists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_assignment WHERE id = ?", Integer.class, assignmentId);
        if (exists == null || exists == 0) {
            throw new IllegalArgumentException("task_assignment not found: " + assignmentId);
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_receipt (assignment_id, submitter_id, content, attachments, "
                            + "created_at) VALUES (?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, assignmentId);
            setNullableLong(ps, 2, submitterId);
            ps.setString(3, content);
            ps.setString(4, attachmentsJson);
            return ps;
        }, keyHolder);
        Long receiptId = requireKey(keyHolder);
        jdbcTemplate.update(
                "UPDATE task_assignment SET receipt_text = ?, receipt_at = NOW() WHERE id = ?",
                content, assignmentId);
        return receiptId;
    }

    @Transactional
    public void updateProgress(Long assignmentId, String status, Integer progress) {
        if (assignmentId == null) {
            throw new IllegalArgumentException("assignmentId must not be null");
        }
        if (status == null || !ASSIGNMENT_STATUSES.contains(status)) {
            throw new IllegalArgumentException("invalid assignment status: " + status);
        }
        if (progress == null || progress < 0 || progress > 100) {
            throw new IllegalArgumentException("progress must be between 0 and 100: " + progress);
        }
        jdbcTemplate.update(
                "UPDATE task_assignment SET status = ?, progress = ? WHERE id = ?",
                status, progress, assignmentId);
    }

    public Map<String, Object> summary(Long bookId) {
        if (bookId == null) {
            throw new IllegalArgumentException("bookId must not be null");
        }
        Integer totalValue = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ?",
                Integer.class, bookId);
        int total = totalValue == null ? 0 : totalValue;
        Integer doneValue = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? AND status = 'DONE'",
                Integer.class, bookId);
        int doneCount = doneValue == null ? 0 : doneValue;
        Integer overdueValue = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_assignment WHERE task_book_id = ? "
                        + "AND due_at IS NOT NULL AND NOW() > due_at AND status <> 'DONE'",
                Integer.class, bookId);
        int overdueCount = overdueValue == null ? 0 : overdueValue;
        double completionRate = total == 0 ? 0.0 : (double) doneCount / total;

        Map<Long, List<String>> receiptSummary = new LinkedHashMap<>();
        jdbcTemplate.query(
                "SELECT assignee_id, receipt_text FROM task_assignment "
                        + "WHERE task_book_id = ? AND receipt_text IS NOT NULL ORDER BY id",
                rs -> {
                    Long assigneeId = rs.getObject("assignee_id", Long.class);
                    String receiptText = rs.getString("receipt_text");
                    receiptSummary.computeIfAbsent(assigneeId, key -> new ArrayList<>())
                            .add(receiptText);
                },
                bookId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("doneCount", doneCount);
        result.put("completionRate", completionRate);
        result.put("overdueCount", overdueCount);
        result.put("receiptSummary", receiptSummary);
        return result;
    }

    public String weeklyReport(Long bookId) {
        if (bookId == null) {
            throw new IllegalArgumentException("bookId must not be null");
        }
        List<Map<String, Object>> books = jdbcTemplate.query(
                "SELECT title, period_start, period_end FROM task_book WHERE id = ?",
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("title", rs.getString("title"));
                    row.put("periodStart", rs.getObject("period_start"));
                    row.put("periodEnd", rs.getObject("period_end"));
                    return row;
                },
                bookId);
        if (books.isEmpty()) {
            throw new IllegalArgumentException("task_book not found: " + bookId);
        }
        Map<String, Object> book = books.get(0);
        Map<String, Object> summary = summary(bookId);
        int total = ((Number) summary.get("total")).intValue();
        int doneCount = ((Number) summary.get("doneCount")).intValue();
        double completionRate = ((Number) summary.get("completionRate")).doubleValue();
        int overdueCount = ((Number) summary.get("overdueCount")).intValue();

        List<String> lines = new ArrayList<>();
        lines.add("# 任务书周报：" + book.get("title"));
        lines.add("");
        lines.add("周期：" + book.get("periodStart") + " ~ " + book.get("periodEnd"));
        lines.add("汇总：总数 " + total
                + " / 完成数 " + doneCount
                + " / 完成率 " + String.format(Locale.ROOT, "%.2f%%", completionRate * 100)
                + " / 逾期数 " + overdueCount);
        lines.add("");
        lines.add("| 责任人 | 任务 | 状态 | 进度 | 回执 |");
        lines.add("| --- | --- | --- | --- | --- |");
        jdbcTemplate.query(
                "SELECT a.assignee_id, u.real_name, a.title, a.status, a.progress, a.receipt_text "
                        + "FROM task_assignment a LEFT JOIN `user` u ON u.id = a.assignee_id "
                        + "WHERE a.task_book_id = ? ORDER BY a.id",
                rs -> {
                    Long assigneeId = rs.getObject("assignee_id", Long.class);
                    String realName = rs.getString("real_name");
                    String owner = realName == null || realName.isBlank()
                            ? String.valueOf(assigneeId)
                            : realName;
                    String title = rs.getString("title");
                    String status = rs.getString("status");
                    Integer progress = rs.getObject("progress", Integer.class);
                    String receipt = rs.getString("receipt_text");
                    lines.add("| " + escapeCell(owner)
                            + " | " + escapeCell(title)
                            + " | " + escapeCell(status)
                            + " | " + (progress == null ? "0" : progress) + "%"
                            + " | " + escapeCell(receipt == null || receipt.isBlank()
                                    ? "-" : receipt)
                            + " |");
                },
                bookId);
        return String.join("\n", lines);
    }

    private List<Long> resolveTargetUsers(String mode, List<Long> requestedTargets) {
        List<Long> cleaned = new ArrayList<>();
        for (Long id : requestedTargets) {
            if (id != null) {
                cleaned.add(id);
            }
        }
        if ("BY_PERSON".equals(mode)) {
            return new ArrayList<>(new LinkedHashSet<>(cleaned));
        }
        if (cleaned.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(cleaned.size(), "?"));
        String column = "BY_POSITION".equals(mode) ? "position_id" : "dept_id";
        List<Long> rows = jdbcTemplate.query(
                "SELECT id FROM `user` WHERE " + column + " IN (" + placeholders + ") ORDER BY id",
                (rs, rowNum) -> rs.getObject("id", Long.class),
                cleaned.toArray());
        return new ArrayList<>(new LinkedHashSet<>(rows));
    }

    private void requireJsonArray(String json, String fieldName) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must be a JSON array");
        }
        Object parsed;
        try {
            parsed = objectMapper.readValue(json, Object.class);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(fieldName + " must be a JSON array", ex);
        }
        if (!(parsed instanceof List<?>)) {
            throw new IllegalArgumentException(fieldName + " must be a JSON array");
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> parseArrayOfObjects(String json, String fieldName) {
        requireJsonArray(json, fieldName);
        List<Object> parsed = objectMapper.readValue(json, List.class);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : parsed) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException(fieldName + " items must be JSON objects");
            }
            result.add((Map<String, Object>) map);
        }
        return result;
    }

    private static String firstString(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    private static Integer intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String escapeCell(String value) {
        if (value == null) {
            return "-";
        }
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value)
            throws java.sql.SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static Long requireKey(KeyHolder keyHolder) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Unable to obtain generated key");
        }
        return key.longValue();
    }

    private record TaskItemRow(
            Long id, String itemKey, String title, String description, Object dueAt) {
    }

    public record PublishResult(
            Long bookId, String status, int targetUserCount,
            int assignmentCount, int notificationCount) {
    }
}
