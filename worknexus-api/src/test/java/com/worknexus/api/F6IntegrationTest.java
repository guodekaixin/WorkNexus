package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.common.TraceContext;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"worknexus.auth.enabled=true"})
@AutoConfigureMockMvc
class F6IntegrationTest {

    private static final String PREFIX = "f6_";
    private static final long ID_BASE = 993001L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String suffix;
    private String topUsername;
    private String topPassword;

    @BeforeEach
    void setUp() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        topUsername = PREFIX + "top_" + suffix;
        topPassword = "pw-" + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void phoneIsEncryptedAndProfileViewsAreAudited() throws Exception {
        String phone = "13812345678";
        long topId = bootstrapTopAdmin(phone);
        String topToken = loginToken(topUsername, topPassword);
        String storedPhone = jdbcTemplate.queryForObject(
                "SELECT phone FROM `user` WHERE id = ?", String.class, topId);
        assertEquals("138****5678", storedPhone);
        byte[] cipher = jdbcTemplate.queryForObject(
                "SELECT phone_cipher FROM `user` WHERE id = ?", byte[].class, topId);
        assertNotNull(cipher);
        assertFalse(new String(cipher, StandardCharsets.UTF_8).contains(phone));

        Map<String, Object> profile = jsonGet("/api/me/profile", topToken);
        assertEquals("138****5678", profile.get("phoneMasked"));
        assertEquals("TOP", profile.get("tier"));

        Map<String, Object> decrypted = jsonGet("/api/me/phone", topToken);
        assertEquals(phone, decrypted.get("phone"));
        assertEquals(1, count(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'PHONE_DECRYPT' "
                        + "AND target_type = 'USER' AND target_id = ?", topId));

        String lowerUsername = PREFIX + "staff_" + suffix;
        String lowerPassword = "pw-" + UUID.randomUUID();
        long lowerId = createUser(topToken, lowerUsername, lowerPassword, "LOWER", null);
        String lowerToken = loginToken(lowerUsername, lowerPassword);

        MvcResult missingPurpose = mockMvc.perform(get("/api/profiles/" + topId)
                        .header("Authorization", "Bearer " + lowerToken))
                .andReturn();
        assertEquals(400, missingPurpose.getResponse().getStatus());
        assertEquals("40001", json(missingPurpose).get("code"));

        MvcResult lowerDenied = mockMvc.perform(get("/api/profiles/" + topId)
                        .param("purpose", "核对通讯录")
                        .header("Authorization", "Bearer " + lowerToken))
                .andReturn();
        assertEquals(403, lowerDenied.getResponse().getStatus());
        assertEquals("40304", json(lowerDenied).get("code"));

        MvcResult topViewsLower = mockMvc.perform(get("/api/profiles/" + lowerId)
                        .param("purpose", "核对通讯录")
                        .header("Authorization", "Bearer " + topToken))
                .andReturn();
        assertEquals(200, topViewsLower.getResponse().getStatus());
        assertEquals("F6账户", json(topViewsLower).get("realName"));

        List<Map<String, Object>> views = jsonList(getWithToken("/api/me/profile-views", lowerToken));
        assertTrue(views.stream().anyMatch(v -> "核对通讯录".equals(v.get("purpose"))
                && topId == ((Number) v.get("viewerId")).longValue()));
        List<Map<String, Object>> topViews = jsonList(getWithToken("/api/me/profile-views", topToken));
        assertTrue(topViews.stream().noneMatch(v -> "核对通讯录".equals(v.get("purpose"))));

        String otherUsername = PREFIX + "other_" + suffix;
        long otherId = createUser(topToken, otherUsername, "pw-" + UUID.randomUUID(), "LOWER", null);
        MvcResult forbidden = mockMvc.perform(get("/api/profiles/" + otherId)
                        .param("purpose", "越权查看")
                        .header("Authorization", "Bearer " + lowerToken))
                .andReturn();
        assertEquals(403, forbidden.getResponse().getStatus());
        assertEquals("40304", json(forbidden).get("code"));
    }

    @Test
    void exportRequiresSecondConfirmAndWritesOwnAudit() throws Exception {
        long topId = bootstrapTopAdmin(null);
        String topToken = loginToken(topUsername, topPassword);
        long fileId = insertFileAsset(topId, "F6导出验收文件.txt");

        MvcResult create = mockMvc.perform(post("/api/exports")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "resource", "MY_FILES", "purpose", "月度文件汇总"))))
                .andReturn();
        assertEquals(201, create.getResponse().getStatus());
        Map<String, Object> created = json(create);
        assertEquals("PENDING_CONFIRM", created.get("status"));
        long exportId = ((Number) created.get("exportId")).longValue();
        assertEquals(1, ((Number) created.get("rowCount")).intValue());

        MvcResult confirm = mockMvc.perform(post("/api/exports/" + exportId + "/confirm")
                        .header("Authorization", "Bearer " + topToken))
                .andReturn();
        assertEquals(200, confirm.getResponse().getStatus());
        Map<String, Object> confirmed = json(confirm);
        assertEquals("CONFIRMED", confirmed.get("status"));
        assertTrue(String.valueOf(confirmed.get("content")).contains("F6导出验收文件.txt"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action = 'DATA_EXPORT' "
                + "AND target_type = 'EXPORT' AND target_id = ?", exportId));

        MvcResult second = mockMvc.perform(post("/api/exports/" + exportId + "/confirm")
                        .header("Authorization", "Bearer " + topToken))
                .andReturn();
        assertEquals(409, second.getResponse().getStatus());
        assertEquals("40902", json(second).get("code"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action = 'DATA_EXPORT' "
                + "AND target_type = 'EXPORT' AND target_id = ?", exportId));

        MvcResult cancelCreate = mockMvc.perform(post("/api/exports")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("resource", "MY_TASKS"))))
                .andReturn();
        long cancelId = ((Number) json(cancelCreate).get("exportId")).longValue();
        assertEquals("CANCELLED", json(mockMvc.perform(post("/api/exports/" + cancelId + "/cancel")
                        .header("Authorization", "Bearer " + topToken)).andReturn()).get("status"));

        assertNotNull(fileId);
    }

    @Test
    void myTasksLibraryAndOverdueEventWorkTogether() throws Exception {
        bootstrapTopAdmin(null);
        String topToken = loginToken(topUsername, topPassword);
        long topId = ((Number) jsonGet("/api/auth/me", topToken).get("userId")).longValue();
        insertFileAsset(topId, "F6资料库文件.txt");

        long bookId = insertTaskBook("F6任务书-" + suffix);
        long assignmentId = insertAssignment(bookId, topId, "F6逾期事项-" + suffix);

        Map<String, Object> tasks = jsonGet("/api/me/tasks", topToken);
        Map<String, Object> counts = asMap(tasks.get("counts"));
        assertEquals(1, ((Number) counts.get("todo")).intValue());
        assertEquals(1, ((Number) counts.get("overdue")).intValue());
        List<Map<String, Object>> items = asList(tasks.get("items"));
        assertEquals(assignmentId, ((Number) items.get(0).get("assignmentId")).longValue());
        assertTrue(Boolean.TRUE.equals(items.get(0).get("overdue")));

        Map<String, Object> scan = json(mockMvc.perform(post("/api/tasks/overdue/scan")
                        .header("Authorization", "Bearer " + topToken))
                .andReturn());
        assertTrue(((Number) scan.get("notified")).intValue() >= 1);
        assertEquals(1, count(
                "SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 'TASK_OVERDUE' "
                        + "AND title LIKE ?", topId, "%F6逾期事项-%"));

        List<Map<String, Object>> files = jsonList(getWithToken("/api/library/files", topToken));
        assertTrue(files.stream().anyMatch(f -> "F6资料库文件.txt".equals(f.get("fileName"))));
        assertEquals(200, mockMvc.perform(get("/api/library/shared")
                        .header("Authorization", "Bearer " + topToken)).andReturn().getResponse().getStatus());
        assertEquals(200, mockMvc.perform(get("/api/library/distributions")
                        .header("Authorization", "Bearer " + topToken)).andReturn().getResponse().getStatus());
        assertEquals(200, mockMvc.perform(get("/api/library/assistant-outputs")
                        .header("Authorization", "Bearer " + topToken)).andReturn().getResponse().getStatus());
    }

    @Test
    void categoriesTagsAndHoldoutFreezeAreTopOnly() throws Exception {
        bootstrapTopAdmin(null);
        String topToken = loginToken(topUsername, topPassword);
        String lowerUsername = PREFIX + "staff_" + suffix;
        String lowerPassword = "pw-" + UUID.randomUUID();
        createUser(topToken, lowerUsername, lowerPassword, "LOWER", null);
        String lowerToken = loginToken(lowerUsername, lowerPassword);

        assertEquals(403, mockMvc.perform(get("/api/console/categories")
                        .header("Authorization", "Bearer " + lowerToken))
                .andReturn().getResponse().getStatus());

        String catName = "F6类目-" + suffix;
        MvcResult catResult = mockMvc.perform(post("/api/console/categories")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", catName,
                                "ruleExpr", "{\"and\":[{\"field\":\"doc_type\",\"op\":\"==\",\"value\":\"周报\"}]}"))))
                .andReturn();
        assertEquals(201, catResult.getResponse().getStatus());
        long parentId = ((Number) json(catResult).get("id")).longValue();

        MvcResult dup = mockMvc.perform(post("/api/console/categories")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", catName))))
                .andReturn();
        assertEquals(409, dup.getResponse().getStatus());
        assertEquals("40903", json(dup).get("code"));

        MvcResult child = mockMvc.perform(post("/api/console/categories")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", catName + "-子", "parentId", parentId))))
                .andReturn();
        long childId = ((Number) json(child).get("id")).longValue();
        assertEquals(409, mockMvc.perform(delete("/api/console/categories/" + parentId)
                        .header("Authorization", "Bearer " + topToken))
                .andReturn().getResponse().getStatus());
        assertEquals(200, mockMvc.perform(delete("/api/console/categories/" + childId)
                        .header("Authorization", "Bearer " + topToken))
                .andReturn().getResponse().getStatus());

        String tagName = "F6标签-" + suffix;
        MvcResult tag = mockMvc.perform(post("/api/console/tags")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", tagName))))
                .andReturn();
        assertEquals(201, tag.getResponse().getStatus());
        long tagId = ((Number) json(tag).get("id")).longValue();
        assertEquals(409, mockMvc.perform(post("/api/console/tags")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", tagName))))
                .andReturn().getResponse().getStatus());
        assertEquals(200, mockMvc.perform(delete("/api/console/tags/" + tagId)
                        .header("Authorization", "Bearer " + topToken))
                .andReturn().getResponse().getStatus());

        int datasetCount = 10;
        for (int i = 0; i < datasetCount; i++) {
            jdbcTemplate.update(
                    "INSERT INTO eval_dataset (doc_id, gold_payload, gold_category_id, "
                            + "is_holdout, frozen) VALUES (?, ?, NULL, 0, 0)",
                    ID_BASE + i, "{\"f6\":\"" + suffix + "\"}");
        }
        int beforeTotal = (int) count("SELECT COUNT(*) FROM eval_dataset");
        int beforeFrozen = (int) count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(frozen, 0) = 1");
        int beforeHoldout = (int) count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(is_holdout, 0) = 1");
        int expectedNew = (int) Math.ceil(beforeTotal * 0.2);
        Map<String, Object> freeze = json(mockMvc.perform(post("/api/console/eval/holdout/freeze")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ratio\":0.2}"))
                .andReturn());
        assertEquals(expectedNew, ((Number) freeze.get("frozen")).intValue() - beforeFrozen);
        assertEquals(expectedNew, ((Number) freeze.get("holdout")).intValue() - beforeHoldout);

        Map<String, Object> summary = jsonGet("/api/console/eval/dataset", topToken);
        assertEquals(((Number) freeze.get("frozen")).intValue(),
                ((Number) summary.get("frozen")).intValue());

        assertEquals(200, mockMvc.perform(post("/api/console/eval/holdout/unfreeze")
                        .header("Authorization", "Bearer " + topToken))
                .andReturn().getResponse().getStatus());
        assertEquals(0, count("SELECT COUNT(*) FROM eval_dataset WHERE COALESCE(frozen, 0) = 1 "
                + "AND gold_payload LIKE ?", "%" + suffix + "%"));
    }

    private long bootstrapTopAdmin(String phone) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", topUsername);
        payload.put("password", topPassword);
        payload.put("realName", "F6顶级账户");
        if (phone != null) {
            payload.put("phone", phone);
        }
        MvcResult result = mockMvc.perform(post("/api/bootstrap/top-admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn();
        assertTrue(result.getResponse().getStatus() == 200,
                "bootstrap failed: " + result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return ((Number) json(result).get("userId")).longValue();
    }

    private long createUser(
            String token, String username, String password, String tier, Long deptId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", password);
        payload.put("realName", "F6账户");
        payload.put("tier", tier);
        if (deptId != null) {
            payload.put("deptId", deptId);
        }
        MvcResult result = mockMvc.perform(post("/api/console/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return ((Number) json(result).get("userId")).longValue();
    }

    private long insertFileAsset(long uploaderId, String fileName) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO file_asset (workspace_id, uploader_id, file_name, mime, "
                            + "size_bytes, created_at) VALUES (1, ?, ?, 'text/plain', 128, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, uploaderId);
            ps.setString(2, fileName);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private long insertTaskBook(String title) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_book (creator_id, title, status) "
                            + "VALUES (1, ?, 'DRAFT')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, title);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private long insertAssignment(long bookId, long assigneeId, String title) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO task_assignment (task_book_id, item_key, assignee_id, title, "
                            + "due_at, status, progress) "
                            + "VALUES (?, 'F6-1', ?, ?, ?, 'TODO', 0)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, bookId);
            ps.setLong(2, assigneeId);
            ps.setString(3, title);
            ps.setTimestamp(4, java.sql.Timestamp.valueOf(LocalDateTime.now().minusDays(1)));
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private MvcResult getWithToken(String path, String token) throws Exception {
        return mockMvc.perform(get(path)
                        .header("Authorization", "Bearer " + token))
                .andReturn();
    }

    private Map<String, Object> jsonGet(String path, String token) throws Exception {
        return json(getWithToken(path, token));
    }

    private String loginToken(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "password", password))))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return String.valueOf(json(result).get("token"));
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private Map<String, Object> json(MvcResult result) throws Exception {
        return objectMapper.readValue(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> jsonList(MvcResult result) throws Exception {
        return objectMapper.readValue(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), List.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asList(Object value) {
        return (List<Map<String, Object>>) value;
    }

    private void cleanupOwnRows() {
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM `user` WHERE username LIKE ?", Long.class, PREFIX + "%");
        for (Long id : userIds) {
            jdbcTemplate.update("DELETE FROM notification WHERE user_id = ?", id);
            jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE operator_id = ? "
                            + "OR (target_type = 'USER' AND target_id = ?)", id, id);
            jdbcTemplate.update("DELETE FROM export_request WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM file_asset WHERE uploader_id = ?", id);
            jdbcTemplate.update("DELETE FROM approval WHERE applicant_id = ? OR approver_id = ?", id, id);
            jdbcTemplate.update("DELETE FROM user_role WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM `user` WHERE id = ?", id);
        }
        jdbcTemplate.update("DELETE FROM eval_dataset WHERE gold_payload LIKE ?", "%f6%");
        jdbcTemplate.update("DELETE FROM audit_log WHERE target_type = 'EXPORT' "
                + "AND target_id IN (SELECT id FROM export_request WHERE user_id IN "
                + "(SELECT id FROM `user` WHERE username LIKE ?))", PREFIX + "%");
        jdbcTemplate.update("DELETE FROM category WHERE name LIKE ?", "F6类目-%");
        jdbcTemplate.update("DELETE FROM tag WHERE name LIKE ?", "F6标签-%");
        jdbcTemplate.update("DELETE FROM task_assignment WHERE title LIKE ?", "F6逾期事项-%");
        jdbcTemplate.update("DELETE FROM task_book WHERE title LIKE ?", "F6任务书-%");
        jdbcTemplate.update("DELETE FROM export_request WHERE user_id NOT IN "
                + "(SELECT id FROM `user`)");
    }
}
