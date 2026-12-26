package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.PasswordHasher;
import com.worknexus.common.TraceContext;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
class QueryNlIntegrationTest {

    private static final String USERNAME_PREFIX = "r84_";
    private static final String PATH = "/api/query/nl";
    private static final long DEPT_ROOT = 998001L;
    private static final long DEPT_A = 998002L;
    private static final long DEPT_B = 998003L;
    private static final long TOP_ID = 998101L;
    private static final long STAFF_A_ID = 998102L;
    private static final long STAFF_B_ID = 998103L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Long> extraDocumentIds = new ArrayList<>();

    private String suffix;
    private String topToken;
    private String staffAToken;

    @BeforeEach
    void setUp() throws Exception {
        CurrentUser.clear();
        TraceContext.clear();
        extraDocumentIds.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);

        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, NULL, 'R84根部门', 0)",
                DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'R84研发部', 1)",
                DEPT_A, DEPT_ROOT);
        jdbcTemplate.update(
                "INSERT INTO dept (id, parent_id, name, sort) VALUES (?, ?, 'R84市场部', 2)",
                DEPT_B, DEPT_ROOT);

        long ceoRoleId = roleId("CEO");
        long staffRoleId = roleId("STAFF");
        String password = "pw-" + UUID.randomUUID();

        insertUser(TOP_ID, USERNAME_PREFIX + "top_" + suffix, "R84总裁", DEPT_ROOT, ceoRoleId, password);
        insertUser(STAFF_A_ID, USERNAME_PREFIX + "a_" + suffix, "R84员工A",
                DEPT_A, staffRoleId, password);
        insertUser(STAFF_B_ID, USERNAME_PREFIX + "b_" + suffix, "R84员工B",
                DEPT_B, staffRoleId, password);

        topToken = login(USERNAME_PREFIX + "top_" + suffix, password);
        staffAToken = login(USERNAME_PREFIX + "a_" + suffix, password);

        insertMonthDocument("r84-报销单-A1-" + suffix, DEPT_A, "{\"amount\":100.50}");
        insertMonthDocument("r84-报销单-A2-" + suffix, DEPT_A, "{\"amount\":200.00}");
        insertMonthDocument("r84-报销单-B1-" + suffix, DEPT_B, "{\"amount\":999.00}");

        insertTask(STAFF_A_ID, "r84-任务A-" + suffix, "TODO");
        insertTask(STAFF_B_ID, "r84-任务B-" + suffix, "DONE");
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        List<Long> documentIds = new ArrayList<>(extraDocumentIds);
        cleanupOwnRows();
        assertCleaned(documentIds);
        extraDocumentIds.clear();
    }

    @Test
    void staffASumOfMonthlyReimbursementsIsScopedToDeptA() throws Exception {
        MvcResult result = postJson(staffAToken, Map.of("question", "本月报销单总金额"));
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, Object> body = json(result);
        Map<String, Object> dsl = asMap(body.get("dsl"));
        assertEquals("SUM", dsl.get("metric"));
        assertEquals("amount", dsl.get("field"));
        assertEquals(1, ((Number) body.get("rowCount")).intValue());
        List<Map<String, Object>> rows = asMapList(body.get("rows"));
        assertEquals(1, rows.size());
        assertEquals("合计", rows.get(0).get("label"));
        assertEquals(300.50d, ((Number) rows.get(0).get("value")).doubleValue(), 0.001d);
        assertNotNull(body.get("traceId"));
    }

    @Test
    void groupByDocTypeExcludesOtherDeptDocuments() throws Exception {
        MvcResult result = postJson(staffAToken, Map.of("question", "各类型文档数量"));
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, Object> body = json(result);
        List<Map<String, Object>> rows = asMapList(body.get("rows"));
        Map<String, Object> reimbursement = null;
        for (Map<String, Object> row : rows) {
            if ("报销单".equals(row.get("label"))) {
                reimbursement = row;
            }
        }
        assertNotNull(reimbursement, "rows must contain label=报销单: " + rows);
        assertEquals(2L, ((Number) reimbursement.get("value")).longValue());
    }

    @Test
    void topSeesAllReimbursementDocuments() throws Exception {
        MvcResult result = postJson(topToken, Map.of("question", "报销单文档数量"));
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Map<String, Object> body = json(result);
        List<Map<String, Object>> rows = asMapList(body.get("rows"));
        assertEquals(1, rows.size());
        assertEquals(3L, ((Number) rows.get(0).get("value")).longValue());
    }

    @Test
    void taskQueryRespectsAssigneeScope() throws Exception {
        MvcResult staff = postJson(staffAToken, Map.of("question", "未完成任务数"));
        assertEquals(200, staff.getResponse().getStatus(),
                staff.getResponse().getContentAsString(StandardCharsets.UTF_8));
        List<Map<String, Object>> staffRows = asMapList(json(staff).get("rows"));
        assertEquals(1, staffRows.size());
        assertEquals(1L, ((Number) staffRows.get(0).get("value")).longValue());

        MvcResult top = postJson(topToken, Map.of("question", "未完成任务数"));
        assertEquals(200, top.getResponse().getStatus(),
                top.getResponse().getContentAsString(StandardCharsets.UTF_8));
        List<Map<String, Object>> topRows = asMapList(json(top).get("rows"));
        assertEquals(1, topRows.size());
        assertEquals(2L, ((Number) topRows.get(0).get("value")).longValue());
    }

    @Test
    void blankQuestionIsRejectedAndUnauthenticatedRequestIsRejected() throws Exception {
        MvcResult blank = postJson(staffAToken, Map.of("question", "  "));
        assertEquals(400, blank.getResponse().getStatus());
        assertEquals("40001", json(blank).get("code"));

        MvcResult anonymous = mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("question", "本月报销单总金额"))))
                .andReturn();
        assertEquals(401, anonymous.getResponse().getStatus());
    }

    @Test
    void successfulQueryWritesAuditLog() throws Exception {
        MvcResult result = postJson(staffAToken, Map.of("question", "本月报销单总金额"));
        assertEquals(200, result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'NL_QUERY_RUN' "
                        + "AND operator_id = ?",
                Integer.class, STAFF_A_ID);
        assertTrue(auditCount != null && auditCount >= 1);
    }

    private void insertMonthDocument(String title, long deptId, String payload) {
        Timestamp createdAt = Timestamp.valueOf(
                LocalDate.now().withDayOfMonth(1).atTime(10, 0));
        jdbcTemplate.update(
                "INSERT INTO document (workspace_id, doc_type, title, biz_dept_id, status, "
                        + "created_at, updated_at) VALUES (1, '报销单', ?, ?, 'ARCHIVED', ?, NOW())",
                title, deptId, createdAt);
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM document WHERE title = ? ORDER BY id DESC LIMIT 1",
                Long.class, title);
        extraDocumentIds.add(id);
        jdbcTemplate.update(
                "INSERT INTO data_record (document_id, workspace_id, payload, is_latest, created_at) "
                        + "VALUES (?, 1, ?, 1, NOW())",
                id, payload);
    }

    private void insertTask(long assigneeId, String title, String status) {
        jdbcTemplate.update(
                "INSERT INTO task_assignment (assignee_id, title, status, due_at) "
                        + "VALUES (?, ?, ?, NOW())",
                assigneeId, title, status);
    }

    private MvcResult postJson(String token, Object body) throws Exception {
        return mockMvc.perform(post(PATH)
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
        if (userIds.isEmpty()) {
            userIds = List.of(TOP_ID, STAFF_A_ID, STAFF_B_ID);
        }
        String userMarks = marks(userIds.size());
        jdbcTemplate.update("DELETE FROM audit_log WHERE operator_id IN (" + userMarks + ")",
                userIds.toArray());
        jdbcTemplate.update("DELETE FROM task_assignment WHERE assignee_id IN (" + userMarks + ")",
                userIds.toArray());
        jdbcTemplate.update("DELETE FROM user_role WHERE user_id IN (" + userMarks + ")",
                userIds.toArray());
        jdbcTemplate.update("DELETE FROM `user` WHERE id IN (" + userMarks + ")",
                userIds.toArray());
        if (!documentIds.isEmpty()) {
            String docMarks = marks(documentIds.size());
            jdbcTemplate.update("DELETE FROM data_record WHERE document_id IN (" + docMarks + ")",
                    documentIds.toArray());
            jdbcTemplate.update("DELETE FROM document_acl WHERE document_id IN (" + docMarks + ")",
                    documentIds.toArray());
            jdbcTemplate.update("DELETE FROM document WHERE id IN (" + docMarks + ")",
                    documentIds.toArray());
        }
        jdbcTemplate.update(
                "DELETE FROM dept WHERE id IN (?, ?, ?)", DEPT_ROOT, DEPT_A, DEPT_B);
    }

    private void assertCleaned(List<Long> documentIds) {
        List<Long> userIds = List.of(TOP_ID, STAFF_A_ID, STAFF_B_ID);
        assertEquals(0, count("SELECT COUNT(*) FROM `user` WHERE username LIKE ?",
                USERNAME_PREFIX + "%"));
        assertEquals(0, count("SELECT COUNT(*) FROM dept WHERE id IN (?, ?, ?)",
                DEPT_ROOT, DEPT_A, DEPT_B));
        assertEquals(0, count("SELECT COUNT(*) FROM audit_log WHERE operator_id IN (?, ?, ?)",
                userIds.toArray()));
        assertEquals(0, count("SELECT COUNT(*) FROM task_assignment WHERE assignee_id IN (?, ?, ?)",
                userIds.toArray()));
        if (!documentIds.isEmpty()) {
            String docMarks = marks(documentIds.size());
            assertEquals(0, count("SELECT COUNT(*) FROM data_record WHERE document_id IN ("
                    + docMarks + ")", documentIds.toArray()));
            assertEquals(0, count("SELECT COUNT(*) FROM document WHERE id IN ("
                    + docMarks + ")", documentIds.toArray()));
        }
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static String marks(int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> "?")
                .collect(Collectors.joining(","));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, Map.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object value) {
        if (value == null) {
            return List.of();
        }
        return (List<Map<String, Object>>) value;
    }
}
