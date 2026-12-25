package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
class ConsoleIntegrationTest {

    private static final String TEST_USERNAME_PREFIX = "f3_";
    private static final long TEST_ID_BASE = 992001L;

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
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        topUsername = TEST_USERNAME_PREFIX + "top_" + suffix;
        topPassword = "pw-" + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void bootstrapTopAdminCanLoginAndReadConsoleSummaryAndUsers() throws Exception {
        long topId = bootstrapTopAdmin();
        Map<String, Object> login = login(topUsername, topPassword);
        String token = String.valueOf(login.get("token"));
        assertEquals(topId, ((Number) login.get("userId")).longValue());
        assertEquals("TOP", login.get("tier"));
        assertTrue(asStringList(login.get("roles")).contains("CEO"));

        Map<String, Object> me = json(mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + token))
                .andReturn());
        assertEquals("TOP", me.get("tier"));

        MvcResult summaryResult = mockMvc.perform(get("/api/console/summary")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
        assertEquals(200, summaryResult.getResponse().getStatus());
        Map<String, Object> summary = json(summaryResult);
        long dbUserCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `user`", Long.class);
        long dbDocumentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document", Long.class);
        long dbTaskCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM process_task", Long.class);
        long dbAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log", Long.class);
        assertEquals(dbUserCount, ((Number) summary.get("userCount")).longValue());
        assertEquals(dbDocumentCount, ((Number) summary.get("documentCount")).longValue());
        assertEquals(dbTaskCount, ((Number) summary.get("taskCount")).longValue());
        assertEquals(dbAuditCount, ((Number) summary.get("auditCount")).longValue());
        Map<String, Object> tierCounts = asMap(summary.get("tierCounts"));
        assertTrue(tierCounts.containsKey("TOP"));
        assertTrue(tierCounts.containsKey("UPPER"));
        assertTrue(tierCounts.containsKey("LOWER"));
        long tierSum = tierCounts.values().stream()
                .mapToLong(value -> ((Number) value).longValue()).sum();
        assertEquals(dbUserCount, tierSum);

        MvcResult usersResult = mockMvc.perform(get("/api/console/users")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
        assertEquals(200, usersResult.getResponse().getStatus());
        String usersContent = usersResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(usersContent.contains(topPassword));
        assertFalse(usersContent.contains("password"));
        assertFalse(usersContent.contains("password_hash"));
        List<Map<String, Object>> users = jsonList(usersResult);
        Map<String, Object> topRow = users.stream()
                .filter(row -> ((Number) row.get("userId")).longValue() == topId)
                .findFirst()
                .orElseThrow();
        assertEquals(topUsername, topRow.get("username"));
        assertEquals("TOP", topRow.get("tier"));
        assertEquals(Boolean.TRUE, topRow.get("isTopAdmin"));
        assertEquals("ACTIVE", topRow.get("status"));
        assertTrue(asStringList(topRow.get("roles")).contains("CEO"));
    }

    @Test
    void topAdminDistributesUpperAndLowerAccountsWithApprovalAndAudit() throws Exception {
        long topId = bootstrapTopAdmin();
        String token = loginToken(topUsername, topPassword);

        String upperUsername = TEST_USERNAME_PREFIX + "upper_" + suffix;
        String upperPassword = "pw-" + UUID.randomUUID();
        MvcResult upperResult = createUser(token, upperUsername, upperPassword, "上级账号", "UPPER", null);
        assertEquals(200, upperResult.getResponse().getStatus());
        Map<String, Object> upperBody = json(upperResult);
        long upperId = ((Number) upperBody.get("userId")).longValue();
        assertEquals(upperUsername, upperBody.get("username"));
        assertEquals("UPPER", upperBody.get("tier"));
        assertEquals(List.of("VP"), asStringList(upperBody.get("roles")));
        assertFalse(upperBody.containsKey("password"));
        assertFalse(upperBody.containsKey("passwordHash"));
        assertFalse(upperBody.containsKey("password_hash"));
        assertFalse(upperResult.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .contains(upperPassword));

        String lowerUsername = TEST_USERNAME_PREFIX + "lower_" + suffix;
        String lowerPassword = "pw-" + UUID.randomUUID();
        MvcResult lowerResult = createUser(token, lowerUsername, lowerPassword, null, "LOWER", null);
        assertEquals(200, lowerResult.getResponse().getStatus());
        Map<String, Object> lowerBody = json(lowerResult);
        long lowerId = ((Number) lowerBody.get("userId")).longValue();
        assertEquals("LOWER", lowerBody.get("tier"));
        assertEquals(List.of("STAFF"), asStringList(lowerBody.get("roles")));

        Map<String, Object> upperRow = jdbcTemplate.queryForMap(
                "SELECT status, is_top_admin, password_hash FROM `user` WHERE id = ?", upperId);
        assertEquals("ACTIVE", upperRow.get("status"));
        assertEquals(null, upperRow.get("is_top_admin"));
        assertTrue(PasswordHasher.verify(upperPassword, String.valueOf(upperRow.get("password_hash"))));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_role ur JOIN `role` r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.code = 'VP'",
                Integer.class, upperId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_role ur JOIN `role` r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.code = 'STAFF'",
                Integer.class, lowerId));

        List<Map<String, Object>> approvals = jdbcTemplate.queryForList(
                "SELECT apply_type, applicant_id, approver_id, payload, status FROM approval "
                        + "WHERE applicant_id = ? AND apply_type = 'ROLE' ORDER BY id",
                topId);
        assertEquals(2, approvals.size());
        for (Map<String, Object> approval : approvals) {
            assertEquals(topId, ((Number) approval.get("applicant_id")).longValue());
            assertEquals(topId, ((Number) approval.get("approver_id")).longValue());
            assertEquals("APPROVED", approval.get("status"));
            String payload = String.valueOf(approval.get("payload"));
            assertTrue(payload.contains("username"));
            assertTrue(payload.contains("tier"));
            assertTrue(payload.contains("roleCode"));
        }
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval WHERE applicant_id = ? AND status = 'APPROVED' "
                        + "AND payload LIKE ?",
                Integer.class, topId, "%" + upperUsername + "%") == 1);
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval WHERE applicant_id = ? AND status = 'APPROVED' "
                        + "AND payload LIKE ?",
                Integer.class, topId, "%" + lowerUsername + "%") == 1);
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'TOP_DISTRIBUTED_ACCOUNT' "
                        + "AND operator_id = ? AND target_id IN (?, ?)",
                Integer.class, topId, upperId, lowerId));

        MvcResult approvalsResult = mockMvc.perform(get("/api/console/approvals")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
        assertEquals(200, approvalsResult.getResponse().getStatus());
        List<Map<String, Object>> approvalItems = jsonList(approvalsResult);
        assertTrue(approvalItems.size() >= 2);
        Map<String, Object> firstApproval = approvalItems.get(0);
        assertTrue(firstApproval.containsKey("id"));
        assertTrue(firstApproval.containsKey("applyType"));
        assertTrue(firstApproval.containsKey("applicantId"));
        assertTrue(firstApproval.containsKey("approverId"));
        assertTrue(firstApproval.containsKey("payload"));
        assertTrue(firstApproval.containsKey("status"));
        assertTrue(firstApproval.containsKey("createdAt"));
        assertTrue(firstApproval.containsKey("handledAt"));

        MvcResult auditResult = mockMvc.perform(get("/api/console/audit")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
        assertEquals(200, auditResult.getResponse().getStatus());
        List<Map<String, Object>> auditItems = jsonList(auditResult);
        assertFalse(auditItems.isEmpty());
        assertTrue(auditItems.size() <= 50);
        assertTrue(auditItems.stream()
                .anyMatch(item -> "TOP_DISTRIBUTED_ACCOUNT".equals(item.get("action"))));
        assertTrue(auditItems.stream().allMatch(item -> item.containsKey("operatorId")
                && item.containsKey("action")
                && item.containsKey("targetType")
                && item.containsKey("targetId")
                && item.containsKey("createdAt")));
    }

    @Test
    void creatingTopTierAccountReturns400And40001() throws Exception {
        long topId = bootstrapTopAdmin();
        String token = loginToken(topUsername, topPassword);
        String username = TEST_USERNAME_PREFIX + "toptry_" + suffix;

        MvcResult result = createUser(token, username, "pw-" + UUID.randomUUID(), null, "TOP", null);
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE username = ?", Integer.class, username));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE is_top_admin = 1", Integer.class));
        assertEquals(topId, jdbcTemplate.queryForObject(
                "SELECT id FROM `user` WHERE is_top_admin = 1", Long.class));
    }

    @Test
    void upperAndLowerAreForbiddenOnConsoleEndpoints() throws Exception {
        bootstrapTopAdmin();
        String topToken = loginToken(topUsername, topPassword);

        String upperUsername = TEST_USERNAME_PREFIX + "upper_" + suffix;
        String upperPassword = "pw-" + UUID.randomUUID();
        assertEquals(200, createUser(topToken, upperUsername, upperPassword, null, "UPPER", null)
                .getResponse().getStatus());
        String lowerUsername = TEST_USERNAME_PREFIX + "lower_" + suffix;
        String lowerPassword = "pw-" + UUID.randomUUID();
        assertEquals(200, createUser(topToken, lowerUsername, lowerPassword, null, "LOWER", null)
                .getResponse().getStatus());

        Map<String, Object> upperLogin = login(upperUsername, upperPassword);
        assertEquals("UPPER", upperLogin.get("tier"));
        String upperToken = String.valueOf(upperLogin.get("token"));
        Map<String, Object> lowerLogin = login(lowerUsername, lowerPassword);
        assertEquals("LOWER", lowerLogin.get("tier"));
        String lowerToken = String.valueOf(lowerLogin.get("token"));

        for (String token : List.of(upperToken, lowerToken)) {
            MvcResult summary = mockMvc.perform(get("/api/console/summary")
                            .header("Authorization", "Bearer " + token))
                    .andReturn();
            assertEquals(403, summary.getResponse().getStatus());
            assertEquals("40304", json(summary).get("code"));

            MvcResult create = createUser(token,
                    TEST_USERNAME_PREFIX + "denied_" + UUID.randomUUID().toString()
                            .replace("-", "").substring(0, 8),
                    "pw-" + UUID.randomUUID(), null, "LOWER", null);
            assertEquals(403, create.getResponse().getStatus());
            assertEquals("40304", json(create).get("code"));
        }
    }

    @Test
    void disablingTopAccountIsRejectedWith400And40001() throws Exception {
        long topId = bootstrapTopAdmin();
        String token = loginToken(topUsername, topPassword);

        MvcResult result = mockMvc.perform(patch("/api/console/users/" + topId + "/status")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", "DISABLED"))))
                .andReturn();
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM `user` WHERE id = ?", String.class, topId));
    }

    @Test
    void disabledLowerAccountCannotLogin() throws Exception {
        bootstrapTopAdmin();
        String topToken = loginToken(topUsername, topPassword);
        String lowerUsername = TEST_USERNAME_PREFIX + "lower_" + suffix;
        String lowerPassword = "pw-" + UUID.randomUUID();
        long lowerId = ((Number) json(createUser(
                        topToken, lowerUsername, lowerPassword, null, "LOWER", null)).get("userId"))
                .longValue();
        assertNotNull(loginToken(lowerUsername, lowerPassword));

        MvcResult patch = mockMvc.perform(patch("/api/console/users/" + lowerId + "/status")
                        .header("Authorization", "Bearer " + topToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", "DISABLED"))))
                .andReturn();
        assertEquals(200, patch.getResponse().getStatus());
        Map<String, Object> patchBody = json(patch);
        assertEquals(lowerId, ((Number) patchBody.get("userId")).longValue());
        assertEquals("DISABLED", patchBody.get("status"));
        assertEquals("DISABLED", jdbcTemplate.queryForObject(
                "SELECT status FROM `user` WHERE id = ?", String.class, lowerId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'TOP_TOGGLE_USER_STATUS' "
                        + "AND target_type = 'USER' AND target_id = ?",
                Integer.class, lowerId));

        MvcResult relogin = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", lowerUsername, "password", lowerPassword))))
                .andReturn();
        assertEquals(401, relogin.getResponse().getStatus());
        assertEquals("40100", json(relogin).get("code"));
    }

    @Test
    void approvalSubmitByLowerAndDecisionByUpperAndTop() throws Exception {
        long topId = bootstrapTopAdmin();
        String topToken = loginToken(topUsername, topPassword);
        String upperUsername = TEST_USERNAME_PREFIX + "upper_" + suffix;
        String upperPassword = "pw-" + UUID.randomUUID();
        assertEquals(200, createUser(topToken, upperUsername, upperPassword, null, "UPPER", null)
                .getResponse().getStatus());
        String lowerUsername = TEST_USERNAME_PREFIX + "lower_" + suffix;
        String lowerPassword = "pw-" + UUID.randomUUID();
        long lowerId = ((Number) json(createUser(
                        topToken, lowerUsername, lowerPassword, null, "LOWER", null)).get("userId"))
                .longValue();
        String upperToken = loginToken(upperUsername, upperPassword);
        String lowerToken = loginToken(lowerUsername, lowerPassword);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", "测试部门");
        payload.put("parentId", 1);
        Map<String, Object> submitBody = new LinkedHashMap<>();
        submitBody.put("applyType", "DEPT");
        submitBody.put("payload", payload);
        MvcResult submit = mockMvc.perform(post("/api/approvals")
                        .header("Authorization", "Bearer " + lowerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(submitBody)))
                .andReturn();
        assertEquals(200, submit.getResponse().getStatus());
        Map<String, Object> approval = json(submit);
        long approvalId = ((Number) approval.get("id")).longValue();
        assertEquals("DEPT", approval.get("applyType"));
        assertEquals(lowerId, ((Number) approval.get("applicantId")).longValue());
        assertEquals(topId, ((Number) approval.get("approverId")).longValue());
        assertEquals("PENDING", approval.get("status"));
        assertEquals("测试部门", asMap(approval.get("payload")).get("name"));

        MvcResult upperDecision = mockMvc.perform(
                        post("/api/approvals/" + approvalId + "/decision")
                                .header("Authorization", "Bearer " + upperToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(
                                        Map.of("decision", "APPROVED"))))
                .andReturn();
        assertEquals(403, upperDecision.getResponse().getStatus());
        assertEquals("40304", json(upperDecision).get("code"));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval WHERE id = ?", String.class, approvalId));

        MvcResult topDecision = mockMvc.perform(
                        post("/api/approvals/" + approvalId + "/decision")
                                .header("Authorization", "Bearer " + topToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(
                                        Map.of("decision", "APPROVED"))))
                .andReturn();
        assertEquals(200, topDecision.getResponse().getStatus());
        Map<String, Object> decided = json(topDecision);
        assertEquals("APPROVED", decided.get("status"));
        assertNotNull(decided.get("handledAt"));
        assertEquals(topId, ((Number) decided.get("approverId")).longValue());
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, handled_at, approver_id FROM approval WHERE id = ?", approvalId);
        assertEquals("APPROVED", row.get("status"));
        assertNotNull(row.get("handled_at"));
        assertEquals(topId, ((Number) row.get("approver_id")).longValue());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'TOP_DECIDE_APPROVAL' "
                        + "AND target_type = 'APPROVAL' AND target_id = ? AND operator_id = ?",
                Integer.class, approvalId, topId));

        MvcResult secondDecision = mockMvc.perform(
                        post("/api/approvals/" + approvalId + "/decision")
                                .header("Authorization", "Bearer " + topToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(
                                        Map.of("decision", "REJECTED"))))
                .andReturn();
        assertEquals(400, secondDecision.getResponse().getStatus());
        assertEquals("40001", json(secondDecision).get("code"));
    }

    private long bootstrapTopAdmin() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", topUsername);
        payload.put("password", topPassword);
        payload.put("realName", "F3顶级账户");
        MvcResult result = mockMvc.perform(post("/api/bootstrap/top-admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(result.getResponse().getStatus() == 200,
                "bootstrap failed: status=" + result.getResponse().getStatus() + " body=" + content);
        return ((Number) json(result).get("userId")).longValue();
    }

    private String loginToken(String username, String password) throws Exception {
        Map<String, Object> body = login(username, password);
        return String.valueOf(body.get("token"));
    }

    private Map<String, Object> login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "password", password))))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus());
        return json(result);
    }

    private MvcResult createUser(
            String token,
            String username,
            String password,
            String realName,
            String tier,
            Long deptId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", password);
        if (realName != null) {
            payload.put("realName", realName);
        }
        payload.put("tier", tier);
        if (deptId != null) {
            payload.put("deptId", deptId);
        }
        return mockMvc.perform(post("/api/console/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn();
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
    private static List<String> asStringList(Object value) {
        return ((List<Object>) value).stream().map(String::valueOf).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    private void cleanupOwnRows() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM `user` WHERE username LIKE ? OR id >= ?",
                Long.class, TEST_USERNAME_PREFIX + "%", TEST_ID_BASE);
        for (Long id : ids) {
            jdbcTemplate.update("DELETE FROM user_role WHERE user_id = ?", id);
            jdbcTemplate.update(
                    "DELETE FROM approval WHERE applicant_id = ? OR approver_id = ?", id, id);
            jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE operator_id = ? "
                            + "OR (target_type = 'USER' AND target_id = ?)",
                    id, id);
            jdbcTemplate.update("DELETE FROM `user` WHERE id = ?", id);
        }
    }
}
