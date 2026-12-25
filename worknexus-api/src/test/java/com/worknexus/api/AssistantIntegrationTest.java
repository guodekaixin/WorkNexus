package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.PasswordHasher;
import com.worknexus.common.TraceContext;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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
class AssistantIntegrationTest {

    private static final String USERNAME_PREFIX = "f5_";
    private static final String BASE = "/api/assistant";
    private static final String NO_RESULT_REPLY =
            "暂时没有找到你有权限查看的相关资料。你可以直接上传文件或粘贴数据让我处理，或换一个关键词再问。";
    private static final long DEPT_ROOT = 996001L;
    private static final long DEPT_A = 996002L;
    private static final long DEPT_B = 996003L;
    private static final long TOP_ID = 996101L;
    private static final long STAFF_A_ID = 996102L;
    private static final long STAFF_B_ID = 996103L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Long> extraDocumentIds = new ArrayList<>();
    private final List<String> extraCategoryNames = new ArrayList<>();

    private String suffix;
    private String topToken;
    private String staffAToken;
    private String staffBToken;

    @BeforeEach
    void setUp() throws Exception {
        CurrentUser.clear();
        TraceContext.clear();
        extraDocumentIds.clear();
        extraCategoryNames.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);

        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, NULL, 'F5根部门', 0)",
                DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'F5研发部', 1)",
                DEPT_A, DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'F5市场部', 2)",
                DEPT_B, DEPT_ROOT);

        long ceoRoleId = roleId("CEO");
        long staffRoleId = roleId("STAFF");
        String password = "pw-" + UUID.randomUUID();

        insertUser(TOP_ID, USERNAME_PREFIX + "top_" + suffix, "F5总裁", DEPT_ROOT, ceoRoleId, password);
        insertUser(STAFF_A_ID, USERNAME_PREFIX + "a_" + suffix, "F5员工A",
                DEPT_A, staffRoleId, password);
        insertUser(STAFF_B_ID, USERNAME_PREFIX + "b_" + suffix, "F5员工B",
                DEPT_B, staffRoleId, password);

        topToken = login(USERNAME_PREFIX + "top_" + suffix, password);
        staffAToken = login(USERNAME_PREFIX + "a_" + suffix, password);
        staffBToken = login(USERNAME_PREFIX + "b_" + suffix, password);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
        extraDocumentIds.clear();
        extraCategoryNames.clear();
    }

    @Test
    void sessionAndMessageBasics() throws Exception {
        MvcResult noAuth = mockMvc.perform(get(BASE + "/sessions")).andReturn();
        assertEquals(401, noAuth.getResponse().getStatus());
        assertEquals("40100", json(noAuth).get("code"));

        MvcResult created = postJson(staffAToken, BASE + "/sessions", Map.of());
        assertEquals(201, created.getResponse().getStatus());
        Map<String, Object> createdBody = json(created);
        long sessionId = number(createdBody, "id");
        assertEquals("新会话", createdBody.get("title"));
        assertNotNull(createdBody.get("createdAt"));

        String content = "你好，帮我找不存在的资料 " + suffix;
        MvcResult asked = postJson(
                staffAToken, BASE + "/sessions/" + sessionId + "/messages",
                Map.of("content", content));
        assertEquals(200, asked.getResponse().getStatus());
        Map<String, Object> askBody = json(asked);
        List<Map<String, Object>> messages = asMapList(askBody.get("messages"));
        assertEquals(2, messages.size());
        assertEquals("USER", messages.get(0).get("role"));
        assertEquals("TEXT", messages.get(0).get("kind"));
        assertEquals("ASSISTANT", messages.get(1).get("role"));
        assertEquals(NO_RESULT_REPLY, messages.get(1).get("content"));
        assertTrue(String.valueOf(messages.get(1).get("traceId")).startsWith("ai-"));
        assertTrue(asMapList(messages.get(1).get("citations")).isEmpty());
        List<?> citations = (List<?>) askBody.get("citations");
        assertNotNull(citations);
        assertTrue(citations.isEmpty());

        MvcResult listResult = mockMvc.perform(get(BASE + "/sessions")
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, listResult.getResponse().getStatus());
        List<Map<String, Object>> sessions = jsonList(listResult);
        Map<String, Object> mine = sessions.stream()
                .filter(session -> number(session, "id") == sessionId)
                .findFirst()
                .orElseThrow();
        assertEquals(2, ((Number) mine.get("messageCount")).intValue());
        String expectedTitle = content.substring(0, Math.min(24, content.length()));
        assertEquals(expectedTitle, mine.get("title"));

        MvcResult detail = mockMvc.perform(get(BASE + "/sessions/" + sessionId)
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, detail.getResponse().getStatus());
        Map<String, Object> detailBody = json(detail);
        assertEquals(2, asMapList(detailBody.get("messages")).size());
        assertTrue(asMapList(detailBody.get("results")).isEmpty());

        MvcResult foreign = mockMvc.perform(get(BASE + "/sessions/" + sessionId)
                        .header("Authorization", "Bearer " + staffBToken))
                .andReturn();
        assertEquals(404, foreign.getResponse().getStatus());
        assertEquals("40403", json(foreign).get("code"));
        MvcResult foreignAsk = postJson(
                staffBToken, BASE + "/sessions/" + sessionId + "/messages",
                Map.of("content", "越权提问"));
        assertEquals(404, foreignAsk.getResponse().getStatus());
        assertEquals("40403", json(foreignAsk).get("code"));
    }

    @Test
    void submitTextRunsPipelineAndExposesStepsAndSnapshot() throws Exception {
        long sessionId = createSession(staffAToken);
        MvcResult submitted = postJson(
                staffAToken, BASE + "/sessions/" + sessionId + "/submit",
                Map.of("text", "本周完成三项工作，整理为周报。"));
        assertEquals(201, submitted.getResponse().getStatus());
        Map<String, Object> body = json(submitted);
        long resultId = number(body, "resultId");
        long taskId = number(body, "taskId");
        long dataRecordId = number(body, "dataRecordId");
        assertNotNull(body.get("documentId"));
        assertEquals("PENDING_CONFIRM", body.get("status"));
        String taskStatus = String.valueOf(body.get("taskStatus"));
        assertTrue("DONE".equals(taskStatus) || "MANUAL_REVIEW".equals(taskStatus));
        String traceId = String.valueOf(body.get("traceId"));
        assertTrue(traceId.startsWith("ai-"));
        assertNotNull(body.get("fileName"));
        assertNotNull(body.get("summary"));
        List<Map<String, Object>> submitSteps = asMapList(body.get("steps"));
        assertFalse(submitSteps.isEmpty());

        MvcResult stepsResult = mockMvc.perform(get(BASE + "/results/" + resultId + "/steps")
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, stepsResult.getResponse().getStatus());
        Map<String, Object> stepsBody = json(stepsResult);
        assertEquals(resultId, number(stepsBody, "resultId"));
        assertEquals(taskId, number(stepsBody, "taskId"));
        assertEquals(traceId, stepsBody.get("traceId"));
        assertEquals(taskStatus, stepsBody.get("taskStatus"));
        List<Map<String, Object>> steps = asMapList(stepsBody.get("steps"));
        assertFalse(steps.isEmpty());
        assertNotNull(steps.get(0).get("stepName"));
        assertTrue(steps.stream().anyMatch(step -> "RECONSTRUCT".equals(step.get("stepName"))));
        List<?> snapshots = (List<?>) stepsBody.get("snapshots");
        assertNotNull(snapshots);
        assertTrue(snapshots.contains("RECONSTRUCT"));
        List<Map<String, Object>> agentSteps = asMapList(stepsBody.get("agentSteps"));
        assertFalse(agentSteps.isEmpty());

        MvcResult snapshotResult = mockMvc.perform(
                        get("/api/tasks/" + taskId + "/snapshots/RECONSTRUCT")
                                .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, snapshotResult.getResponse().getStatus());
        Map<String, Object> snapshotBody = json(snapshotResult);
        String snapshotContent = String.valueOf(snapshotBody.get("content"));
        assertTrue(snapshotContent.contains("RECONSTRUCT"));
        assertTrue(snapshotContent.contains(String.valueOf(taskId)));

        MvcResult detail = mockMvc.perform(get(BASE + "/results/" + resultId)
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, detail.getResponse().getStatus());
        Map<String, Object> detailBody = json(detail);
        assertEquals(resultId, number(detailBody, "resultId"));
        assertEquals("PENDING_CONFIRM", detailBody.get("status"));
        assertFalse(asMapList(detailBody.get("steps")).isEmpty());
        assertNotNull(detailBody.get("agentSteps"));
        assertNotNull(detailBody.get("reviewStatus"));

        MvcResult pending = mockMvc.perform(get(BASE + "/results/pending")
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, pending.getResponse().getStatus());
        assertTrue(jsonList(pending).stream()
                .anyMatch(item -> number(item, "resultId") == resultId));
    }

    @Test
    void acceptConfirmsOnceAndRejectsRepeat() throws Exception {
        long sessionId = createSession(staffAToken);
        Map<String, Object> submitted = submitText(staffAToken, sessionId, "采纳测试文本");
        long resultId = number(submitted, "resultId");

        MvcResult accepted = postJson(staffAToken, BASE + "/results/" + resultId + "/accept", Map.of());
        assertEquals(200, accepted.getResponse().getStatus());
        Map<String, Object> acceptedBody = json(accepted);
        assertEquals(resultId, number(acceptedBody, "resultId"));
        assertEquals("CONFIRMED", acceptedBody.get("status"));

        MvcResult repeat = postJson(staffAToken, BASE + "/results/" + resultId + "/accept", Map.of());
        assertEquals(409, repeat.getResponse().getStatus());
        assertEquals("40902", json(repeat).get("code"));

        assertEquals("CONFIRMED", jdbcTemplate.queryForObject(
                "SELECT status FROM assistant_result WHERE id = ?", String.class, resultId));
        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'ASSISTANT_ACCEPT' "
                        + "AND target_type = 'ASSISTANT_RESULT' AND target_id = ?",
                Integer.class, resultId);
        assertEquals(1, auditCount);
    }

    @Test
    void reviseFlowsBackToEvalDatasetAndRejectsRepeat() throws Exception {
        long sessionId = createSession(staffAToken);
        Map<String, Object> submitted = submitText(staffAToken, sessionId, "改判测试文本");
        long resultId = number(submitted, "resultId");
        long dataRecordId = number(submitted, "dataRecordId");

        String categoryName = "验收类目-" + suffix;
        extraCategoryNames.add(categoryName);
        MvcResult revised = postJson(
                staffAToken, BASE + "/results/" + resultId + "/revise",
                Map.of("correctedCategoryName", categoryName));
        assertEquals(200, revised.getResponse().getStatus());
        Map<String, Object> body = json(revised);
        assertEquals(resultId, number(body, "resultId"));
        assertEquals("REVISED", body.get("status"));
        long evalDatasetId = number(body, "evalDatasetId");
        long categoryId = number(body, "categoryId");
        assertNotNull(body.get("reviewId"));

        Map<String, Object> evalRow = jdbcTemplate.queryForMap(
                "SELECT gold_category_id, source FROM eval_dataset WHERE id = ?", evalDatasetId);
        assertEquals(categoryId, ((Number) evalRow.get("gold_category_id")).longValue());
        assertEquals("人工复核回流", evalRow.get("source"));
        Long recordCategoryId = jdbcTemplate.queryForObject(
                "SELECT category_id FROM data_record WHERE id = ?", Long.class, dataRecordId);
        assertEquals(categoryId, recordCategoryId);
        Map<String, Object> resultRow = jdbcTemplate.queryForMap(
                "SELECT status, final_category_id, eval_dataset_id FROM assistant_result "
                        + "WHERE id = ?",
                resultId);
        assertEquals("REVISED", resultRow.get("status"));
        assertEquals(categoryId, ((Number) resultRow.get("final_category_id")).longValue());
        assertEquals(evalDatasetId, ((Number) resultRow.get("eval_dataset_id")).longValue());
        assertEquals(categoryName, jdbcTemplate.queryForObject(
                "SELECT name FROM category WHERE id = ?", String.class, categoryId));

        MvcResult repeat = postJson(
                staffAToken, BASE + "/results/" + resultId + "/revise",
                Map.of("correctedCategoryName", categoryName));
        assertEquals(409, repeat.getResponse().getStatus());
        assertEquals("40902", json(repeat).get("code"));
    }

    @Test
    void rejectMarksReviewRejectedWithoutWritingEvalDataset() throws Exception {
        long sessionId = createSession(staffAToken);
        Map<String, Object> submitted = submitText(staffAToken, sessionId, "驳回测试文本");
        long resultId = number(submitted, "resultId");
        long documentId = number(submitted, "documentId");

        MvcResult rejected = postJson(
                staffAToken, BASE + "/results/" + resultId + "/reject",
                Map.of("reason", "不准确"));
        assertEquals(200, rejected.getResponse().getStatus());
        Map<String, Object> body = json(rejected);
        assertEquals(resultId, number(body, "resultId"));
        assertEquals("REJECTED", body.get("status"));
        long reviewId = number(body, "reviewId");

        assertEquals("REJECTED", jdbcTemplate.queryForObject(
                "SELECT status FROM review_queue WHERE id = ?", String.class, reviewId));
        String payload = jdbcTemplate.queryForObject(
                "SELECT human_payload FROM review_queue WHERE id = ?", String.class, reviewId);
        assertTrue(payload != null && payload.contains("rejectReason")
                && payload.contains("不准确"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM eval_dataset WHERE doc_id = ?", Integer.class, documentId));
        assertEquals("REJECTED", jdbcTemplate.queryForObject(
                "SELECT status FROM assistant_result WHERE id = ?",
                String.class, resultId));

        MvcResult repeat = postJson(
                staffAToken, BASE + "/results/" + resultId + "/reject",
                Map.of("reason", "不准确"));
        assertEquals(409, repeat.getResponse().getStatus());
        assertEquals("40902", json(repeat).get("code"));
    }

    @Test
    void retrievalFiltersByDeptAclExpiryAndTop() throws Exception {
        String keyword = "检索关键词" + suffix;
        long docA = insertDocument("A部门资料 " + keyword, DEPT_A);
        long docB = insertDocument("B部门资料 " + keyword, DEPT_B);

        jdbcTemplate.update(
                "INSERT INTO document_acl (document_id, user_id, permission, granted_by, "
                        + "expires_at, status, created_at) "
                        + "VALUES (?, ?, 'READ_ONLY', ?, NULL, 'ACTIVE', NOW())",
                docA, STAFF_A_ID, TOP_ID);

        long sessionA = createSession(staffAToken);
        Map<String, Object> firstAsk = ask(staffAToken, sessionA, keyword);
        List<Long> firstIds = citationDocumentIds(firstAsk);
        assertTrue(firstIds.contains(docA));
        assertFalse(firstIds.contains(docB));
        assertTrue(((Number) firstAsk.get("filteredOut")).intValue() >= 1);

        jdbcTemplate.update(
                "INSERT INTO document_acl (document_id, user_id, permission, granted_by, "
                        + "expires_at, status, created_at) "
                        + "VALUES (?, ?, 'READ_ONLY', ?, DATE_ADD(NOW(), INTERVAL 1 DAY), "
                        + "'ACTIVE', NOW())",
                docB, STAFF_A_ID, TOP_ID);
        Map<String, Object> secondAsk = ask(staffAToken, sessionA, keyword);
        List<Long> secondIds = citationDocumentIds(secondAsk);
        assertTrue(secondIds.contains(docA));
        assertTrue(secondIds.contains(docB));

        jdbcTemplate.update(
                "UPDATE document_acl SET expires_at = DATE_SUB(NOW(), INTERVAL 1 DAY) "
                        + "WHERE document_id = ? AND user_id = ?",
                docB, STAFF_A_ID);
        Map<String, Object> thirdAsk = ask(staffAToken, sessionA, keyword);
        List<Long> thirdIds = citationDocumentIds(thirdAsk);
        assertTrue(thirdIds.contains(docA));
        assertFalse(thirdIds.contains(docB));

        long topSession = createSession(topToken);
        Map<String, Object> topAsk = ask(topToken, topSession, keyword);
        List<Long> topIds = citationDocumentIds(topAsk);
        assertTrue(topIds.contains(docA));
        assertTrue(topIds.contains(docB));
        assertEquals(0, ((Number) topAsk.get("filteredOut")).intValue());
    }

    @Test
    void toolsAndCategoriesAreListed() throws Exception {
        MvcResult tools = mockMvc.perform(get(BASE + "/tools")
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, tools.getResponse().getStatus());
        Map<String, Object> toolsBody = json(tools);
        assertEquals(15, ((Number) toolsBody.get("count")).intValue());
        List<Map<String, Object>> toolItems = asMapList(toolsBody.get("tools"));
        assertEquals(15, toolItems.size());
        for (Map<String, Object> item : toolItems) {
            assertNotNull(item.get("name"));
            assertNotNull(item.get("description"));
            assertFalse(String.valueOf(item.get("description")).isBlank());
        }

        MvcResult categories = mockMvc.perform(get(BASE + "/categories")
                        .header("Authorization", "Bearer " + staffAToken))
                .andReturn();
        assertEquals(200, categories.getResponse().getStatus());
        assertNotNull(jsonList(categories));
    }

    private long insertDocument(String title, long deptId) {
        jdbcTemplate.update(
                "INSERT INTO document (workspace_id, doc_type, title, biz_dept_id, status, "
                        + "created_at, updated_at) VALUES (1, 'TESTDOC', ?, ?, 'ARCHIVED', NOW(), NOW())",
                title, deptId);
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM document WHERE title = ? ORDER BY id DESC LIMIT 1",
                Long.class, title);
        extraDocumentIds.add(id);
        return id;
    }

    private long createSession(String token) throws Exception {
        MvcResult created = postJson(token, BASE + "/sessions", Map.of());
        assertEquals(201, created.getResponse().getStatus());
        return number(json(created), "id");
    }

    private Map<String, Object> submitText(String token, long sessionId, String text)
            throws Exception {
        MvcResult submitted = postJson(
                token, BASE + "/sessions/" + sessionId + "/submit", Map.of("text", text));
        assertEquals(201, submitted.getResponse().getStatus());
        return json(submitted);
    }

    private Map<String, Object> ask(String token, long sessionId, String content)
            throws Exception {
        MvcResult asked = postJson(
                token, BASE + "/sessions/" + sessionId + "/messages",
                Map.of("content", content));
        assertEquals(200, asked.getResponse().getStatus());
        return json(asked);
    }

    private List<Long> citationDocumentIds(Map<String, Object> askBody) {
        List<Map<String, Object>> citations = asMapList(askBody.get("citations"));
        return citations.stream()
                .map(item -> ((Number) item.get("documentId")).longValue())
                .collect(Collectors.toList());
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
        List<Long> sessionIds = new ArrayList<>();
        List<Long> resultIds = new ArrayList<>();
        Set<Long> taskIds = new LinkedHashSet<>();
        Set<Long> documentIds = new LinkedHashSet<>(extraDocumentIds);
        Set<Long> dataRecordIds = new LinkedHashSet<>();
        Set<Long> reviewIds = new LinkedHashSet<>();
        Set<Long> evalDatasetIds = new LinkedHashSet<>();
        Set<Long> assetIds = new LinkedHashSet<>();
        Set<Long> conversationIds = new LinkedHashSet<>();

        if (!userIds.isEmpty()) {
            sessionIds.addAll(queryIds(
                    "SELECT id FROM assistant_session WHERE user_id IN (%s)", userIds));
            List<Map<String, Object>> results = jdbcTemplate.queryForList(
                    "SELECT id, task_id, document_id, data_record_id, review_id, eval_dataset_id "
                            + "FROM assistant_result WHERE user_id IN ("
                            + marks(userIds.size()) + ")",
                    userIds.toArray());
            for (Map<String, Object> row : results) {
                resultIds.add(((Number) row.get("id")).longValue());
                addLong(taskIds, row.get("task_id"));
                addLong(documentIds, row.get("document_id"));
                addLong(dataRecordIds, row.get("data_record_id"));
                addLong(reviewIds, row.get("review_id"));
                addLong(evalDatasetIds, row.get("eval_dataset_id"));
            }
            assetIds.addAll(queryIds(
                    "SELECT id FROM file_asset WHERE uploader_id IN (%s)", userIds));
        }
        if (!assetIds.isEmpty()) {
            documentIds.addAll(queryIds(
                    "SELECT id FROM document WHERE file_asset_id IN (%s)", assetIds));
        }
        if (!documentIds.isEmpty()) {
            dataRecordIds.addAll(queryIds(
                    "SELECT id FROM data_record WHERE document_id IN (%s)", documentIds));
            reviewIds.addAll(queryIds(
                    "SELECT id FROM review_queue WHERE document_id IN (%s)", documentIds));
            evalDatasetIds.addAll(queryIds(
                    "SELECT id FROM eval_dataset WHERE doc_id IN (%s)", documentIds));
        }
        if (!dataRecordIds.isEmpty()) {
            taskIds.addAll(queryIds(
                    "SELECT id FROM process_task WHERE data_record_id IN (%s)", dataRecordIds));
            reviewIds.addAll(queryIds(
                    "SELECT id FROM review_queue WHERE data_record_id IN (%s)", dataRecordIds));
        }
        if (!taskIds.isEmpty()) {
            conversationIds.addAll(queryIds(
                    "SELECT id FROM conversation WHERE type = 'TASK' AND ref_id IN (%s)", taskIds));
        }
        if (!reviewIds.isEmpty()) {
            conversationIds.addAll(queryIds(
                    "SELECT id FROM conversation WHERE type = 'REVIEW' AND ref_id IN (%s)",
                    reviewIds));
        }

        if (!conversationIds.isEmpty()) {
            deleteIn("DELETE FROM message WHERE conversation_id IN (%s)", conversationIds);
            deleteIn("DELETE FROM conversation_member WHERE conversation_id IN (%s)",
                    conversationIds);
            deleteIn("DELETE FROM conversation WHERE id IN (%s)", conversationIds);
        }
        if (!taskIds.isEmpty()) {
            deleteIn("DELETE FROM agent_step WHERE run_id IN "
                    + "(SELECT id FROM agent_run WHERE task_id IN (%s))", taskIds);
            deleteIn("DELETE FROM agent_run WHERE task_id IN (%s)", taskIds);
            deleteIn("DELETE FROM task_step WHERE task_id IN (%s)", taskIds);
            deleteIn("DELETE FROM process_task WHERE id IN (%s)", taskIds);
        }
        if (!documentIds.isEmpty()) {
            deleteIn("DELETE FROM archive_record WHERE document_id IN (%s)", documentIds);
            deleteIn("DELETE FROM document_acl WHERE document_id IN (%s)", documentIds);
        }
        if (!dataRecordIds.isEmpty()) {
            deleteIn("DELETE FROM archive_record WHERE data_record_id IN (%s)", dataRecordIds);
        }
        if (!reviewIds.isEmpty()) {
            deleteIn("DELETE FROM review_queue WHERE id IN (%s)", reviewIds);
        }
        if (!evalDatasetIds.isEmpty()) {
            deleteIn("DELETE FROM eval_dataset WHERE id IN (%s)", evalDatasetIds);
        }
        if (!documentIds.isEmpty()) {
            deleteIn("DELETE FROM eval_dataset WHERE doc_id IN (%s)", documentIds);
        }
        if (!dataRecordIds.isEmpty()) {
            deleteIn("DELETE FROM data_record WHERE id IN (%s)", dataRecordIds);
        }
        if (!documentIds.isEmpty()) {
            deleteIn("DELETE FROM document WHERE id IN (%s)", documentIds);
        }
        if (!assetIds.isEmpty()) {
            deleteIn("DELETE FROM file_asset WHERE id IN (%s)", assetIds);
        }
        if (!sessionIds.isEmpty()) {
            deleteIn("DELETE FROM assistant_message WHERE session_id IN (%s)",
                    sessionIds);
            deleteIn("DELETE FROM assistant_result WHERE session_id IN (%s)",
                    sessionIds);
        }
        if (!resultIds.isEmpty()) {
            deleteIn("DELETE FROM audit_log WHERE target_type = 'ASSISTANT_RESULT' "
                    + "AND target_id IN (%s)", resultIds);
            deleteIn("DELETE FROM assistant_result WHERE id IN (%s)", resultIds);
        }
        if (!userIds.isEmpty()) {
            deleteIn("DELETE FROM assistant_result WHERE user_id IN (%s)", userIds);
            deleteIn("DELETE FROM assistant_session WHERE user_id IN (%s)", userIds);
            deleteIn("DELETE FROM file_asset WHERE uploader_id IN (%s)", userIds);
            deleteIn("DELETE FROM import_operation WHERE operator_id IN (%s)", userIds);
            deleteIn("DELETE FROM document_acl WHERE user_id IN (%s)", userIds);
            deleteIn("DELETE FROM notification WHERE user_id IN (%s)", userIds);
            deleteIn("DELETE FROM audit_log WHERE operator_id IN (%s)", userIds);
            deleteIn("DELETE FROM user_role WHERE user_id IN (%s)", userIds);
            deleteIn("DELETE FROM `user` WHERE id IN (%s)", userIds);
        }
        for (String categoryName : extraCategoryNames) {
            jdbcTemplate.update("DELETE FROM category WHERE name = ?", categoryName);
        }
        jdbcTemplate.update(
                "DELETE FROM experience_case WHERE failure_pattern = 'ASSISTANT_REVISE' "
                        + "AND doc_type = 'text'");
        jdbcTemplate.update(
                "DELETE FROM dept WHERE id IN (?, ?, ?)", DEPT_ROOT, DEPT_A, DEPT_B);
    }

    private List<Long> queryIds(String sqlTemplate, Set<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String sql = String.format(sqlTemplate, marks(ids.size()));
        return jdbcTemplate.queryForList(sql, Long.class, ids.toArray());
    }

    private List<Long> queryIds(String sqlTemplate, List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String sql = String.format(sqlTemplate, marks(ids.size()));
        return jdbcTemplate.queryForList(sql, Long.class, ids.toArray());
    }

    private void deleteIn(String sqlTemplate, Set<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        String sql = String.format(sqlTemplate, marks(ids.size()));
        jdbcTemplate.update(sql, ids.toArray());
    }

    private void deleteIn(String sqlTemplate, List<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        String sql = String.format(sqlTemplate, marks(ids.size()));
        jdbcTemplate.update(sql, ids.toArray());
    }

    private static String marks(int count) {
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(index -> "?")
                .collect(Collectors.joining(","));
    }

    private static void addLong(Set<Long> target, Object value) {
        if (value instanceof Number number) {
            target.add(number.longValue());
        }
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

    private static long number(Map<String, Object> item, String field) {
        return ((Number) item.get(field)).longValue();
    }
}
