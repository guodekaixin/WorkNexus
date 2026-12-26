package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.PasswordHasher;
import com.worknexus.common.TraceContext;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
class RagIntegrationTest {

    private static final String USERNAME_PREFIX = "r82_";
    private static final String BASE = "/api/assistant";
    private static final long DEPT_ROOT = 997001L;
    private static final long DEPT_A = 997002L;
    private static final long DEPT_B = 997003L;
    private static final long TOP_ID = 997101L;
    private static final long STAFF_A_ID = 997102L;
    private static final long STAFF_B_ID = 997103L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Long> extraDocumentIds = new ArrayList<>();

    private String suffix;
    private String topToken;
    private String staffAToken;
    private String staffBToken;
    private long docA;
    private long docB;

    @BeforeEach
    void setUp() throws Exception {
        CurrentUser.clear();
        TraceContext.clear();
        extraDocumentIds.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);

        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, NULL, 'R82根部门', 0)",
                DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'R82研发部', 1)",
                DEPT_A, DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'R82市场部', 2)",
                DEPT_B, DEPT_ROOT);

        long ceoRoleId = roleId("CEO");
        long staffRoleId = roleId("STAFF");
        String password = "pw-" + UUID.randomUUID();

        insertUser(TOP_ID, USERNAME_PREFIX + "top_" + suffix, "R82总裁", DEPT_ROOT, ceoRoleId, password);
        insertUser(STAFF_A_ID, USERNAME_PREFIX + "a_" + suffix, "R82员工A",
                DEPT_A, staffRoleId, password);
        insertUser(STAFF_B_ID, USERNAME_PREFIX + "b_" + suffix, "R82员工B",
                DEPT_B, staffRoleId, password);

        topToken = login(USERNAME_PREFIX + "top_" + suffix, password);
        staffAToken = login(USERNAME_PREFIX + "a_" + suffix, password);
        staffBToken = login(USERNAME_PREFIX + "b_" + suffix, password);

        docA = insertDocument("r82-年度预算-" + suffix, DEPT_A);
        docB = insertDocument("r82-市场方案-" + suffix, DEPT_B);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
        extraDocumentIds.clear();
    }

    @Test
    void topSeesDocumentAndWritesAudit() throws Exception {
        String question = "r82-年度预算-" + suffix;
        MvcResult result = postJson(
                topToken, BASE + "/rag/ask", Map.of("question", question));
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, Object> body = json(result);
        String answer = String.valueOf(body.get("answer"));
        assertNotNull(body.get("answer"));
        assertFalse(answer.isBlank());
        List<Long> citationIds = citationDocumentIds(body);
        assertTrue(citationIds.contains(docA));
        assertNotNull(body.get("traceId"));
        assertFalse(String.valueOf(body.get("traceId")).isBlank());

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'ASSISTANT_RAG_ASK' "
                        + "AND operator_id = ?",
                Integer.class, TOP_ID);
        assertTrue(auditCount != null && auditCount >= 1);
    }

    @Test
    void deptScopeFiltersUnauthorizedDocuments() throws Exception {
        String question = "r82-年度预算-" + suffix;

        MvcResult allowed = postJson(
                staffAToken, BASE + "/rag/ask", Map.of("question", question));
        assertEquals(200, allowed.getResponse().getStatus(),
                allowed.getResponse().getContentAsString(StandardCharsets.UTF_8));
        List<Long> allowedIds = citationDocumentIds(json(allowed));
        assertTrue(allowedIds.contains(docA));

        MvcResult denied = postJson(
                staffBToken, BASE + "/rag/ask", Map.of("question", question));
        assertEquals(200, denied.getResponse().getStatus(),
                denied.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, Object> deniedBody = json(denied);
        List<Long> deniedIds = citationDocumentIds(deniedBody);
        assertFalse(deniedIds.contains(docA));
        assertTrue(((Number) deniedBody.get("filteredOut")).intValue() >= 1);
    }

    @Test
    void blankQuestionIsRejected() throws Exception {
        MvcResult result = postJson(
                topToken, BASE + "/rag/ask", Map.of("question", "   "));
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
    }

    @Test
    void tooLongQuestionIsRejected() throws Exception {
        String question = "a".repeat(2001);
        MvcResult result = postJson(
                topToken, BASE + "/rag/ask", Map.of("question", question));
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
    }

    @Test
    void unauthenticatedRequestIsRejected() throws Exception {
        MvcResult result = mockMvc.perform(post(BASE + "/rag/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("question", "r82-年度预算-" + suffix))))
                .andReturn();
        assertEquals(401, result.getResponse().getStatus());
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

    private List<Long> citationDocumentIds(Map<String, Object> body) {
        List<Map<String, Object>> citations = asMapList(body.get("citations"));
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> item : citations) {
            ids.add(((Number) item.get("documentId")).longValue());
        }
        return ids;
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
        List<Long> documentIds = new ArrayList<>(extraDocumentIds);
        if (!userIds.isEmpty()) {
            String marks = marks(userIds.size());
            jdbcTemplate.update("DELETE FROM audit_log WHERE operator_id IN (" + marks + ")",
                    userIds.toArray());
            jdbcTemplate.update("DELETE FROM user_role WHERE user_id IN (" + marks + ")",
                    userIds.toArray());
            jdbcTemplate.update("DELETE FROM `user` WHERE id IN (" + marks + ")",
                    userIds.toArray());
        }
        if (!documentIds.isEmpty()) {
            String marks = marks(documentIds.size());
            jdbcTemplate.update("DELETE FROM document_acl WHERE document_id IN (" + marks + ")",
                    documentIds.toArray());
            jdbcTemplate.update("DELETE FROM document WHERE id IN (" + marks + ")",
                    documentIds.toArray());
        }
        jdbcTemplate.update(
                "DELETE FROM dept WHERE id IN (?, ?, ?)", DEPT_ROOT, DEPT_A, DEPT_B);
    }

    private static String marks(int count) {
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(index -> "?")
                .collect(java.util.stream.Collectors.joining(","));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, Map.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object value) {
        if (value == null) {
            return List.of();
        }
        return (List<Map<String, Object>>) value;
    }
}
