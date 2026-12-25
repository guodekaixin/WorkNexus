package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.PasswordHasher;
import com.worknexus.common.TraceContext;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"worknexus.auth.enabled=true"})
@AutoConfigureMockMvc
class ForumIntegrationTest {

    private static final String USERNAME_PREFIX = "f4_";
    private static final long DEPT_ROOT = 995001L;
    private static final long DEPT_A = 995002L;
    private static final long DEPT_B = 995003L;
    private static final long DEPT_C = 995004L;
    private static final long CEO_ID = 995001L;
    private static final long VP_ID = 995002L;
    private static final long STAFF_ID = 995003L;
    private static final long OTHER_STAFF_ID = 995004L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String suffix;
    private String ceoToken;
    private String vpToken;
    private String staffToken;
    private String otherStaffToken;

    @BeforeEach
    void setUp() throws Exception {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);

        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, NULL, 'F4根部门', 0)",
                DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'F4研发部', 1)",
                DEPT_A, DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'F4后端组', 2)",
                DEPT_B, DEPT_A);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'F4市场部', 3)",
                DEPT_C, DEPT_ROOT);

        long ceoRoleId = roleId("CEO");
        long vpRoleId = roleId("VP");
        long staffRoleId = roleId("STAFF");
        String password = "pw-" + UUID.randomUUID();

        insertUser(CEO_ID, USERNAME_PREFIX + "ceo_" + suffix, "F4总裁", DEPT_ROOT, ceoRoleId, password);
        insertUser(VP_ID, USERNAME_PREFIX + "vp_" + suffix, "F4副总", DEPT_A, vpRoleId, password);
        insertUser(STAFF_ID, USERNAME_PREFIX + "staff_" + suffix, "F4员工", DEPT_B, staffRoleId, password);
        insertUser(OTHER_STAFF_ID, USERNAME_PREFIX + "other_" + suffix, "F4他部门员工",
                DEPT_C, staffRoleId, password);

        ceoToken = login(USERNAME_PREFIX + "ceo_" + suffix, password);
        vpToken = login(USERNAME_PREFIX + "vp_" + suffix, password);
        staffToken = login(USERNAME_PREFIX + "staff_" + suffix, password);
        otherStaffToken = login(USERNAME_PREFIX + "other_" + suffix, password);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void threeTierVisibilityRules() throws Exception {
        // STAFF 发 DEPT 帖：VP 与 CEO 可见，其他部门 STAFF 不可见
        MvcResult staffDept = createPost(staffToken, 1L, "STAFF的部门帖", "部门内动态", "DEPT");
        assertEquals(201, staffDept.getResponse().getStatus());
        long staffDeptPostId = ((Number) json(staffDept).get("id")).longValue();
        assertEquals("DEPT", json(staffDept).get("visibility"));
        assertEquals("LOWER", json(staffDept).get("authorTier"));
        assertEquals("F4员工", json(staffDept).get("authorName"));
        assertEquals(List.of(), json(staffDept).get("comments"));

        assertEquals(200, getPost(staffToken, staffDeptPostId).getResponse().getStatus());
        assertEquals(200, getPost(vpToken, staffDeptPostId).getResponse().getStatus());
        assertEquals(200, getPost(ceoToken, staffDeptPostId).getResponse().getStatus());
        MvcResult otherHidden = getPost(otherStaffToken, staffDeptPostId);
        assertEquals(404, otherHidden.getResponse().getStatus());
        assertEquals("40402", json(otherHidden).get("code"));

        // VP 发 DEPT 帖：下级 STAFF 看不到
        MvcResult vpDept = createPost(vpToken, 1L, "VP的部门帖", "分管动态", "DEPT");
        assertEquals(201, vpDept.getResponse().getStatus());
        long vpDeptPostId = ((Number) json(vpDept).get("id")).longValue();
        MvcResult staffHidden = getPost(staffToken, vpDeptPostId);
        assertEquals(404, staffHidden.getResponse().getStatus());
        assertEquals("40402", json(staffHidden).get("code"));
        assertEquals(200, getPost(ceoToken, vpDeptPostId).getResponse().getStatus());

        // STAFF 发 PRIVATE 帖：VP 看不到
        MvcResult staffPrivate = createPost(staffToken, 1L, "STAFF的私密帖", "仅自己可见", "PRIVATE");
        assertEquals(201, staffPrivate.getResponse().getStatus());
        long privatePostId = ((Number) json(staffPrivate).get("id")).longValue();
        MvcResult vpHidden = getPost(vpToken, privatePostId);
        assertEquals(404, vpHidden.getResponse().getStatus());
        assertEquals("40402", json(vpHidden).get("code"));
        assertEquals(200, getPost(staffToken, privatePostId).getResponse().getStatus());

        // 评论与点赞同样受可见性约束
        MvcResult hiddenComment = postJson(
                vpToken, "/api/forum/posts/" + privatePostId + "/comments",
                Map.of("content", "越权评论"));
        assertEquals(404, hiddenComment.getResponse().getStatus());
        assertEquals("40402", json(hiddenComment).get("code"));
        MvcResult hiddenLike = mockMvc.perform(
                        post("/api/forum/posts/" + privatePostId + "/like")
                                .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        assertEquals(404, hiddenLike.getResponse().getStatus());
        assertEquals("40402", json(hiddenLike).get("code"));

        // 列表中直接不返回不可见帖
        MvcResult otherList = mockMvc.perform(get("/api/forum/posts")
                        .param("size", "100")
                        .header("Authorization", "Bearer " + otherStaffToken))
                .andReturn();
        assertEquals(200, otherList.getResponse().getStatus());
        List<Map<String, Object>> otherItems = asMapList(json(otherList).get("items"));
        assertTrue(otherItems.stream().noneMatch(item -> idOf(item) == staffDeptPostId));
        assertTrue(otherItems.stream().noneMatch(item -> idOf(item) == vpDeptPostId));

        MvcResult staffList = mockMvc.perform(get("/api/forum/posts")
                        .param("size", "100")
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        List<Map<String, Object>> staffItems = asMapList(json(staffList).get("items"));
        assertTrue(staffItems.stream().anyMatch(item -> idOf(item) == staffDeptPostId));
        assertTrue(staffItems.stream().anyMatch(item -> idOf(item) == privatePostId));
        assertTrue(staffItems.stream().noneMatch(item -> idOf(item) == vpDeptPostId));
    }

    @Test
    void likeTwiceIsIdempotentAndUnlikeIsIdempotent() throws Exception {
        long postId = ((Number) json(createPost(
                staffToken, 2L, "点赞测试帖", "点赞内容", "COMPANY")).get("id")).longValue();

        MvcResult firstLike = mockMvc.perform(
                        post("/api/forum/posts/" + postId + "/like")
                                .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, firstLike.getResponse().getStatus());
        assertEquals(Boolean.TRUE, json(firstLike).get("liked"));
        assertEquals(1, ((Number) json(firstLike).get("likeCount")).intValue());

        MvcResult secondLike = mockMvc.perform(
                        post("/api/forum/posts/" + postId + "/like")
                                .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, secondLike.getResponse().getStatus());
        assertEquals(Boolean.TRUE, json(secondLike).get("liked"));
        assertEquals(1, ((Number) json(secondLike).get("likeCount")).intValue());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM post_reaction WHERE post_id = ?", Integer.class, postId));

        Map<String, Object> detail = json(getPost(staffToken, postId));
        assertEquals(1, ((Number) detail.get("likeCount")).intValue());
        assertEquals(Boolean.TRUE, detail.get("likedByMe"));

        MvcResult firstUnlike = mockMvc.perform(
                        delete("/api/forum/posts/" + postId + "/like")
                                .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, firstUnlike.getResponse().getStatus());
        assertEquals(Boolean.FALSE, json(firstUnlike).get("liked"));
        assertEquals(0, ((Number) json(firstUnlike).get("likeCount")).intValue());

        MvcResult secondUnlike = mockMvc.perform(
                        delete("/api/forum/posts/" + postId + "/like")
                                .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, secondUnlike.getResponse().getStatus());
        assertEquals(Boolean.FALSE, json(secondUnlike).get("liked"));
        assertEquals(0, ((Number) json(secondUnlike).get("likeCount")).intValue());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM post_reaction WHERE post_id = ?", Integer.class, postId));
    }

    @Test
    void searchMatchesKeywordCaseInsensitivelyAndHidesInvisiblePosts() throws Exception {
        String keyword = "f4kw" + suffix;
        long visiblePostId = ((Number) json(createPost(
                staffToken, 1L, "公开帖 " + keyword, "公开正文", "COMPANY")).get("id")).longValue();
        long hiddenPostId = ((Number) json(createPost(
                vpToken, 1L, "VP部门帖 " + keyword, "不可见正文", "DEPT")).get("id")).longValue();

        MvcResult staffSearch = mockMvc.perform(get("/api/forum/posts")
                        .param("q", keyword.toUpperCase())
                        .param("size", "100")
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, staffSearch.getResponse().getStatus());
        Map<String, Object> staffBody = json(staffSearch);
        List<Map<String, Object>> staffItems = asMapList(staffBody.get("items"));
        assertTrue(staffItems.stream().anyMatch(item -> idOf(item) == visiblePostId));
        assertTrue(staffItems.stream().noneMatch(item -> idOf(item) == hiddenPostId));
        assertTrue(((Number) staffBody.get("total")).longValue() >= 1);

        MvcResult vpSearch = mockMvc.perform(get("/api/forum/posts")
                        .param("q", keyword.toLowerCase())
                        .param("size", "100")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn();
        List<Map<String, Object>> vpItems = asMapList(json(vpSearch).get("items"));
        assertTrue(vpItems.stream().anyMatch(item -> idOf(item) == visiblePostId));
        assertTrue(vpItems.stream().anyMatch(item -> idOf(item) == hiddenPostId));

        // 内容命中同样生效
        String contentKeyword = "bodykw" + suffix;
        createPost(staffToken, 2L, "正文检索帖", "这里包含 " + contentKeyword, "COMPANY");
        MvcResult contentSearch = mockMvc.perform(get("/api/forum/posts")
                        .param("q", contentKeyword)
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, contentSearch.getResponse().getStatus());
        List<Map<String, Object>> contentItems =
                asMapList(json(contentSearch).get("items"));
        assertEquals(1, contentItems.size());
        assertTrue(String.valueOf(contentItems.get(0).get("excerpt")).contains(contentKeyword));
    }

    @Test
    void createPostAndCommentValidationAndDetailFields() throws Exception {
        assertEquals(400, createPost(staffToken, 1L, "  ", "正文", "COMPANY")
                .getResponse().getStatus());
        assertEquals("40001", json(createPost(staffToken, 1L, "  ", "正文", "COMPANY"))
                .get("code"));
        assertEquals(400, createPost(staffToken, 1L, "x".repeat(201), "正文", "COMPANY")
                .getResponse().getStatus());
        assertEquals(400, createPost(staffToken, 1L, "标题", " ", "COMPANY")
                .getResponse().getStatus());
        assertEquals(400, createPost(staffToken, 1L, "标题", "x".repeat(20001), "COMPANY")
                .getResponse().getStatus());
        MvcResult badVisibility = createPost(staffToken, 1L, "标题", "正文", "ALL");
        assertEquals(400, badVisibility.getResponse().getStatus());
        assertEquals("40001", json(badVisibility).get("code"));
        MvcResult badTopic = createPost(staffToken, 999999L, "标题", "正文", "COMPANY");
        assertEquals(400, badTopic.getResponse().getStatus());
        assertEquals("40001", json(badTopic).get("code"));

        // visibility 为空默认 COMPANY
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("topicId", 1);
        body.put("title", "默认可见性帖");
        body.put("content", "正文内容");
        MvcResult created = postJson(staffToken, "/api/forum/posts", body);
        assertEquals(201, created.getResponse().getStatus());
        Map<String, Object> createdBody = json(created);
        long postId = ((Number) createdBody.get("id")).longValue();
        assertEquals("COMPANY", createdBody.get("visibility"));
        assertEquals("默认可见性帖", createdBody.get("title"));
        assertEquals("正文内容", createdBody.get("content"));
        assertEquals("正文内容", createdBody.get("excerpt"));
        assertEquals("公告", createdBody.get("topicName"));
        assertEquals("F4员工", createdBody.get("authorName"));
        assertEquals("LOWER", createdBody.get("authorTier"));
        assertEquals(0, ((Number) createdBody.get("commentCount")).intValue());
        assertEquals(0, ((Number) createdBody.get("likeCount")).intValue());
        assertEquals(Boolean.FALSE, createdBody.get("likedByMe"));
        assertNotNull(createdBody.get("createdAt"));
        assertTrue(createdBody.get("createdAt") instanceof String);

        // 评论校验
        MvcResult blankComment = postJson(
                staffToken, "/api/forum/posts/" + postId + "/comments", Map.of("content", " "));
        assertEquals(400, blankComment.getResponse().getStatus());
        assertEquals("40001", json(blankComment).get("code"));
        MvcResult tooLongComment = postJson(
                vpToken, "/api/forum/posts/" + postId + "/comments",
                Map.of("content", "x".repeat(2001)));
        assertEquals(400, tooLongComment.getResponse().getStatus());
        assertEquals("40001", json(tooLongComment).get("code"));

        // 合法评论
        MvcResult comment = postJson(
                vpToken, "/api/forum/posts/" + postId + "/comments",
                Map.of("content", "VP 的评论"));
        assertEquals(201, comment.getResponse().getStatus());
        Map<String, Object> commentBody = json(comment);
        long commentId = ((Number) commentBody.get("id")).longValue();
        assertEquals(postId, ((Number) commentBody.get("postId")).longValue());
        assertEquals(VP_ID, ((Number) commentBody.get("authorId")).longValue());
        assertEquals("F4副总", commentBody.get("authorName"));
        assertEquals("UPPER", commentBody.get("authorTier"));
        assertEquals("VP 的评论", commentBody.get("content"));
        assertNotNull(commentBody.get("createdAt"));

        Map<String, Object> detail = json(getPost(staffToken, postId));
        assertEquals(1, ((Number) detail.get("commentCount")).intValue());
        List<Map<String, Object>> comments = asMapList(detail.get("comments"));
        assertEquals(1, comments.size());
        assertEquals(commentId, ((Number) comments.get(0).get("id")).longValue());
        assertEquals("VP 的评论", comments.get(0).get("content"));
        assertEquals("UPPER", comments.get(0).get("authorTier"));

        // 不存在的帖子返回 404 40402
        MvcResult missing = getPost(staffToken, 88888888L);
        assertEquals(404, missing.getResponse().getStatus());
        assertEquals("40402", json(missing).get("code"));
    }

    @Test
    void topicsIncludeDefaultsAndVisiblePostCounts() throws Exception {
        MvcResult topicsResult = mockMvc.perform(get("/api/forum/topics")
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn();
        assertEquals(200, topicsResult.getResponse().getStatus());
        List<Map<String, Object>> topics = jsonList(topicsResult);
        Map<String, Object> topic1 = topics.stream()
                .filter(t -> ((Number) t.get("id")).longValue() == 1L)
                .findFirst().orElseThrow();
        Map<String, Object> topic2 = topics.stream()
                .filter(t -> ((Number) t.get("id")).longValue() == 2L)
                .findFirst().orElseThrow();
        Map<String, Object> topic3 = topics.stream()
                .filter(t -> ((Number) t.get("id")).longValue() == 3L)
                .findFirst().orElseThrow();
        assertEquals("公告", topic1.get("name"));
        assertEquals("技术交流", topic2.get("name"));
        assertEquals("工作日常", topic3.get("name"));
        long staffBefore = ((Number) topic1.get("postCount")).longValue();

        createPost(staffToken, 1L, "话题计数公开帖", "内容", "COMPANY");
        createPost(vpToken, 1L, "话题计数VP部门帖", "内容", "DEPT");

        List<Map<String, Object>> staffTopics = jsonList(mockMvc.perform(get("/api/forum/topics")
                        .header("Authorization", "Bearer " + staffToken))
                .andReturn());
        long staffAfter = ((Number) staffTopics.stream()
                .filter(t -> ((Number) t.get("id")).longValue() == 1L)
                .findFirst().orElseThrow().get("postCount")).longValue();
        assertEquals(staffBefore + 1, staffAfter);

        List<Map<String, Object>> vpTopics = jsonList(mockMvc.perform(get("/api/forum/topics")
                        .header("Authorization", "Bearer " + vpToken))
                .andReturn());
        long vpAfter = ((Number) vpTopics.stream()
                .filter(t -> ((Number) t.get("id")).longValue() == 1L)
                .findFirst().orElseThrow().get("postCount")).longValue();
        assertEquals(staffBefore + 2, vpAfter);
    }

    private MvcResult createPost(
            String token, Long topicId, String title, String content, String visibility)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (topicId != null) {
            body.put("topicId", topicId);
        }
        body.put("title", title);
        body.put("content", content);
        if (visibility != null) {
            body.put("visibility", visibility);
        }
        return postJson(token, "/api/forum/posts", body);
    }

    private MvcResult getPost(String token, long postId) throws Exception {
        return mockMvc.perform(get("/api/forum/posts/" + postId)
                        .header("Authorization", "Bearer " + token))
                .andReturn();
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

    private void insertUser(
            long id, String username, String realName, long deptId, long roleId, String password) {
        jdbcTemplate.update(
                "INSERT INTO `user` (id, username, real_name, dept_id, status, password_hash, "
                        + "created_at) VALUES (?, ?, ?, ?, 'ACTIVE', ?, NOW())",
                id, username, realName, deptId, PasswordHasher.hash(password));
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
        jdbcTemplate.update(
                "DELETE FROM dept WHERE id IN (?, ?, ?, ?)",
                DEPT_ROOT, DEPT_A, DEPT_B, DEPT_C);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, Map.class);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> jsonList(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, List.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object value) {
        return (List<Map<String, Object>>) value;
    }

    private static long idOf(Map<String, Object> item) {
        return ((Number) item.get("id")).longValue();
    }
}
