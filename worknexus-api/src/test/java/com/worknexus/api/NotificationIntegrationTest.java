package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.PasswordHasher;
import com.worknexus.api.notify.NotificationService;
import com.worknexus.common.TraceContext;
import com.worknexus.domain.event.ClassifiedEvent;
import com.worknexus.domain.event.ReconstructFinishedEvent;
import com.worknexus.domain.event.ReviewCorrectedEvent;
import java.nio.charset.StandardCharsets;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"worknexus.auth.enabled=true"})
@AutoConfigureMockMvc
class NotificationIntegrationTest {

    private static final String USERNAME_PREFIX = "f4_";
    private static final long DEPT_ID = 996001L;
    private static final long STAFF_ID = 996001L;
    private static final long VP_ID = 996002L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String suffix;
    private String staffUsername;
    private String vpUsername;
    private String staffToken;
    private String vpToken;

    @BeforeEach
    void setUp() throws Exception {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        staffUsername = USERNAME_PREFIX + "staff_" + suffix;
        vpUsername = USERNAME_PREFIX + "vp_" + suffix;

        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, NULL, 'F4通知部门', 0)",
                DEPT_ID);
        long staffRoleId = roleId("STAFF");
        long vpRoleId = roleId("VP");
        String password = "pw-" + UUID.randomUUID();
        insertUser(STAFF_ID, staffUsername, "F4发帖人", staffRoleId, password);
        insertUser(VP_ID, vpUsername, "F4被提及人", vpRoleId, password);

        staffToken = login(staffUsername, password);
        vpToken = login(vpUsername, password);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void mentionCommentCreatesNotificationAndReadFlow() throws Exception {
        long postId = ((Number) json(postJson(staffToken, "/api/forum/posts", Map.of(
                "topicId", 1,
                "title", "F4提及测试帖",
                "content", "提及测试正文",
                "visibility", "COMPANY"))).get("id")).longValue();

        String commentContent =
                "@" + vpUsername + " 请查看，@" + vpUsername + " 再次提醒 @nobody_unknown_zz";
        MvcResult commentResult = postJson(
                staffToken, "/api/forum/posts/" + postId + "/comments",
                Map.of("content", commentContent));
        assertEquals(201, commentResult.getResponse().getStatus());
        long commentId = ((Number) json(commentResult).get("id")).longValue();

        MvcResult listResult = mockMvc.perform(get("/api/notifications")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(200, listResult.getResponse().getStatus());
        Map<String, Object> listBody = json(listResult);
        assertEquals(1L, ((Number) listBody.get("unreadCount")).longValue());
        assertEquals(1L, ((Number) listBody.get("total")).longValue());
        List<Map<String, Object>> items = asMapList(listBody.get("items"));
        assertEquals(1, items.size());
        Map<String, Object> item = items.get(0);
        long notificationId = ((Number) item.get("id")).longValue();
        assertEquals("MENTION", item.get("type"));
        assertEquals("F4发帖人 在帖子「F4提及测试帖」中提到了你", item.get("title"));
        assertEquals(Boolean.FALSE, item.get("read"));
        assertNotNull(item.get("createdAt"));
        assertTrue(item.get("createdAt") instanceof String);
        assertTrue(((String) item.get("createdAt")).contains("T"));

        // payload 为原始 JSON 结构，不是被二次转义的字符串
        assertTrue(item.get("payload") instanceof Map);
        Map<String, Object> payload = asMap(item.get("payload"));
        assertEquals(postId, ((Number) payload.get("postId")).longValue());
        assertEquals(commentId, ((Number) payload.get("commentId")).longValue());
        assertEquals(STAFF_ID, ((Number) payload.get("fromUserId")).longValue());
        assertEquals("F4发帖人", payload.get("fromName"));

        // 评论者本人不收到自己的 MENTION
        MvcResult staffUnread = mockMvc.perform(get("/api/notifications/unread-count")
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(0L, ((Number) json(staffUnread).get("unreadCount")).longValue());

        // 单条已读
        MvcResult readResult = mockMvc.perform(
                        post("/api/notifications/" + notificationId + "/read")
                                .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(200, readResult.getResponse().getStatus());
        Map<String, Object> readBody = json(readResult);
        assertEquals(notificationId, ((Number) readBody.get("id")).longValue());
        assertEquals(Boolean.TRUE, readBody.get("read"));
        assertEquals(0L, ((Number) readBody.get("unreadCount")).longValue());

        MvcResult unreadCountResult = mockMvc.perform(get("/api/notifications/unread-count")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(0L, ((Number) json(unreadCountResult).get("unreadCount")).longValue());

        // 非本人读取返回 404 40401
        MvcResult foreignRead = mockMvc.perform(
                        post("/api/notifications/" + notificationId + "/read")
                                .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(404, foreignRead.getResponse().getStatus());
        assertEquals("40401", json(foreignRead).get("code"));
        MvcResult missingRead = mockMvc.perform(
                        post("/api/notifications/88888888/read")
                                .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(404, missingRead.getResponse().getStatus());
        assertEquals("40401", json(missingRead).get("code"));

        // 再产生一条未读后 read-all 归零
        MvcResult secondComment = postJson(
                staffToken, "/api/forum/posts/" + postId + "/comments",
                Map.of("content", "再次 @" + vpUsername));
        assertEquals(201, secondComment.getResponse().getStatus());
        assertEquals(1L, ((Number) json(mockMvc.perform(get("/api/notifications/unread-count")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn()).get("unreadCount")).longValue());

        MvcResult readAll = mockMvc.perform(post("/api/notifications/read-all")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(200, readAll.getResponse().getStatus());
        Map<String, Object> readAllBody = json(readAll);
        assertEquals(1, ((Number) readAllBody.get("updated")).intValue());
        assertEquals(0L, ((Number) readAllBody.get("unreadCount")).longValue());

        assertEquals(0L, ((Number) json(mockMvc.perform(get("/api/notifications/unread-count")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn()).get("unreadCount")).longValue());
    }

    @Test
    void notificationListPaginationFallbackAndUnreadOnly() throws Exception {
        notificationService.insert(VP_ID, "DOC_CLASSIFIED", "通知一", "{\"n\":1}");
        notificationService.insert(VP_ID, "DOC_CLASSIFIED", "通知二", "{\"n\":2}");
        notificationService.insert(VP_ID, "DOC_CLASSIFIED", "通知三", "{\"n\":3}");

        // 非法分页参数回落到 page=1、size=20
        MvcResult fallback = mockMvc.perform(get("/api/notifications")
                        .param("page", "abc")
                        .param("size", "xyz")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(200, fallback.getResponse().getStatus());
        Map<String, Object> fallbackBody = json(fallback);
        assertEquals(3L, ((Number) fallbackBody.get("total")).longValue());
        List<Map<String, Object>> allItems = asMapList(fallbackBody.get("items"));
        assertEquals(3, allItems.size());
        assertEquals("通知三", allItems.get(0).get("title"));
        assertEquals("通知一", allItems.get(2).get("title"));

        MvcResult firstPage = mockMvc.perform(get("/api/notifications")
                        .param("page", "1")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        Map<String, Object> firstPageBody = json(firstPage);
        assertEquals(3L, ((Number) firstPageBody.get("total")).longValue());
        List<Map<String, Object>> firstItems = asMapList(firstPageBody.get("items"));
        assertEquals(2, firstItems.size());
        assertEquals("通知三", firstItems.get(0).get("title"));
        assertEquals("通知二", firstItems.get(1).get("title"));

        MvcResult secondPage = mockMvc.perform(get("/api/notifications")
                        .param("page", "2")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        List<Map<String, Object>> secondItems =
                asMapList(json(secondPage).get("items"));
        assertEquals(1, secondItems.size());
        assertEquals("通知一", secondItems.get(0).get("title"));

        // size 超过上限按 100 处理，仍返回全部 3 条
        MvcResult hugeSize = mockMvc.perform(get("/api/notifications")
                        .param("size", "500")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(3, asMapList(json(hugeSize).get("items")).size());

        long latestId = ((Number) allItems.get(0).get("id")).longValue();
        mockMvc.perform(post("/api/notifications/" + latestId + "/read")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();

        MvcResult unreadOnly = mockMvc.perform(get("/api/notifications")
                        .param("unreadOnly", "true")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        Map<String, Object> unreadBody = json(unreadOnly);
        assertEquals(2L, ((Number) unreadBody.get("total")).longValue());
        assertEquals(2L, ((Number) unreadBody.get("unreadCount")).longValue());
        assertEquals(2, asMapList(unreadBody.get("items")).size());
    }

    @Test
    void eventListenerWritesNotificationsAndSkipsWithoutCurrentUser() throws Exception {
        // 无当前用户时直接跳过，不报错也不写通知
        CurrentUser.clear();
        eventPublisher.publishEvent(new ReviewCorrectedEvent(9001L, 9002L, 9003L));

        CurrentUser.set(VP_ID);
        try {
            eventPublisher.publishEvent(new ReconstructFinishedEvent(101L, 202L));
            eventPublisher.publishEvent(new ClassifiedEvent(101L, 202L, 303L, "RULE", 0.95));
            eventPublisher.publishEvent(new ReviewCorrectedEvent(404L, 202L, 303L));
        } finally {
            CurrentUser.clear();
        }

        MvcResult listResult = mockMvc.perform(get("/api/notifications")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(200, listResult.getResponse().getStatus());
        Map<String, Object> listBody = json(listResult);
        assertEquals(3L, ((Number) listBody.get("total")).longValue());
        assertEquals(3L, ((Number) listBody.get("unreadCount")).longValue());
        List<Map<String, Object>> items = asMapList(listBody.get("items"));
        assertEquals(3, items.size());

        Map<String, Object> reconstruct = items.stream()
                .filter(item -> "PIPELINE_RECONSTRUCTED".equals(item.get("type")))
                .findFirst().orElseThrow();
        assertEquals("文档重构完成：任务 101", reconstruct.get("title"));
        Map<String, Object> reconstructPayload = asMap(reconstruct.get("payload"));
        assertEquals(101L, ((Number) reconstructPayload.get("taskId")).longValue());
        assertEquals(202L, ((Number) reconstructPayload.get("documentId")).longValue());
        assertTrue(reconstructPayload.containsKey("postId"));
        assertTrue(reconstructPayload.get("postId") == null);

        Map<String, Object> classified = items.stream()
                .filter(item -> "DOC_CLASSIFIED".equals(item.get("type")))
                .findFirst().orElseThrow();
        assertEquals("文档分类完成：分类 303", classified.get("title"));
        Map<String, Object> classifiedPayload = asMap(classified.get("payload"));
        assertEquals(101L, ((Number) classifiedPayload.get("taskId")).longValue());
        assertEquals(202L, ((Number) classifiedPayload.get("documentId")).longValue());
        assertEquals(303L, ((Number) classifiedPayload.get("categoryId")).longValue());
        assertEquals("RULE", classifiedPayload.get("basisType"));

        Map<String, Object> corrected = items.stream()
                .filter(item -> "REVIEW_CORRECTED".equals(item.get("type")))
                .findFirst().orElseThrow();
        assertEquals("复核已改判：复核单 404", corrected.get("title"));
        Map<String, Object> correctedPayload = asMap(corrected.get("payload"));
        assertEquals(404L, ((Number) correctedPayload.get("reviewId")).longValue());
        assertEquals(202L, ((Number) correctedPayload.get("documentId")).longValue());
        assertEquals(303L, ((Number) correctedPayload.get("correctedCategoryId")).longValue());

        // 其他用户不受影响
        MvcResult staffUnread = mockMvc.perform(get("/api/notifications/unread-count")
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(0L, ((Number) json(staffUnread).get("unreadCount")).longValue());
    }

    private MvcResult postJson(String token, String path, Object body) throws Exception {
        return mockMvc.perform(post(path)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andReturn();
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "password", password))))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return String.valueOf(json(result).get("token"));
    }

    private void insertUser(long id, String username, String realName, long roleId, String password) {
        jdbcTemplate.update(
                "INSERT INTO `user` (id, username, real_name, dept_id, status, password_hash, "
                        + "created_at) VALUES (?, ?, ?, ?, 'ACTIVE', ?, NOW())",
                id, username, realName, DEPT_ID, PasswordHasher.hash(password));
        jdbcTemplate.update(
                "INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", id, roleId);
    }

    private long roleId(String code) {
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM `role` WHERE code = ? ORDER BY id LIMIT 1", Long.class, code);
        return id == null ? 0L : id;
    }

    private void cleanupOwnRows() {
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM `user` WHERE username LIKE ?", Long.class, USERNAME_PREFIX + "%");
        for (Long userId : userIds) {
            List<Long> postIds = jdbcTemplate.queryForList(
                    "SELECT id FROM post WHERE author_id = ?", Long.class, userId);
            for (Long postId : postIds) {
                jdbcTemplate.update("DELETE FROM post_reaction WHERE post_id = ?", postId);
                jdbcTemplate.update("DELETE FROM post_comment WHERE post_id = ?", postId);
            }
            jdbcTemplate.update("DELETE FROM post_reaction WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_comment WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM notification WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM forum_topic WHERE created_by = ?", userId);
            jdbcTemplate.update("DELETE FROM user_role WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM `user` WHERE id = ?", userId);
        }
        jdbcTemplate.update("DELETE FROM dept WHERE id = ?", DEPT_ID);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, Map.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }
}
