package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.auth.PasswordHasher;
import com.worknexus.api.auth.RbacService;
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

@SpringBootTest(properties = {
        "worknexus.auth.enabled=true",
        "worknexus.auth.bootstrap-password="
})
@AutoConfigureMockMvc
class AuthIntegrationTest {

    private static final long CEO_ROLE_ID = 990001L;
    private static final long STAFF_ROLE_ID = 990002L;
    private static final long INHERIT_ROLE_ID = 990003L;
    private static final long CEO_USER_ID = 990001L;
    private static final long STAFF_USER_ID = 990002L;
    private static final long INHERIT_USER_ID = 990003L;
    private static final long DISABLED_USER_ID = 990004L;
    private static final long SHARE_DOC_ID = 990001L;
    private static final List<String> ALL_PERMISSIONS = List.of(
            "doc:read", "doc:write", "doc:distribute", "task:read", "task:write",
            "user:manage", "role:manage");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RbacService rbacService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String ceoUsername;
    private String staffUsername;
    private String inheritUsername;
    private String disabledUsername;
    private String ceoPassword;
    private String staffPassword;
    private String ceoRoleCode;
    private String staffRoleCode;
    private String inheritRoleCode;

    @BeforeEach
    void setUpFixture() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ceoUsername = "w9_ceo_" + suffix;
        staffUsername = "w9_staff_" + suffix;
        inheritUsername = "w9_inherit_" + suffix;
        disabledUsername = "w9_disabled_" + suffix;
        ceoPassword = "pw-" + UUID.randomUUID();
        staffPassword = "pw-" + UUID.randomUUID();
        ceoRoleCode = "W9_CEO_" + suffix;
        staffRoleCode = "W9_STAFF_" + suffix;
        inheritRoleCode = "W9_INHERIT_" + suffix;

        Map<String, Long> permissionIds = new LinkedHashMap<>();
        for (String code : ALL_PERMISSIONS) {
            jdbcTemplate.update(
                    "INSERT IGNORE INTO permission (code, name) VALUES (?, ?)", code, code);
            permissionIds.put(code, jdbcTemplate.queryForObject(
                    "SELECT id FROM permission WHERE code = ?", Long.class, code));
        }

        jdbcTemplate.update(
                "INSERT INTO `role` (id, parent_id, code, name, data_scope) "
                        + "VALUES (?, NULL, ?, 'W9 CEO', 'ALL')",
                CEO_ROLE_ID, ceoRoleCode);
        jdbcTemplate.update(
                "INSERT INTO `role` (id, parent_id, code, name, data_scope) "
                        + "VALUES (?, ?, ?, 'W9 STAFF', 'SELF')",
                STAFF_ROLE_ID, CEO_ROLE_ID, staffRoleCode);
        jdbcTemplate.update(
                "INSERT INTO `role` (id, parent_id, code, name, data_scope) "
                        + "VALUES (?, ?, ?, 'W9 INHERIT', 'SELF')",
                INHERIT_ROLE_ID, CEO_ROLE_ID, inheritRoleCode);

        for (String code : ALL_PERMISSIONS) {
            jdbcTemplate.update(
                    "INSERT INTO role_permission (role_id, permission_id, grant_type) "
                            + "VALUES (?, ?, 'GRANTED')",
                    CEO_ROLE_ID, permissionIds.get(code));
        }
        for (String code : List.of("doc:read", "task:read", "task:write")) {
            jdbcTemplate.update(
                    "INSERT INTO role_permission (role_id, permission_id, grant_type) "
                            + "VALUES (?, ?, 'GRANTED')",
                    STAFF_ROLE_ID, permissionIds.get(code));
        }
        jdbcTemplate.update(
                "INSERT INTO role_permission (role_id, permission_id, grant_type) "
                        + "VALUES (?, ?, 'DENIED')",
                INHERIT_ROLE_ID, permissionIds.get("doc:distribute"));

        insertUser(CEO_USER_ID, ceoUsername, "ACTIVE", PasswordHasher.hash(ceoPassword));
        insertUser(STAFF_USER_ID, staffUsername, "ACTIVE", PasswordHasher.hash(staffPassword));
        insertUser(INHERIT_USER_ID, inheritUsername, "ACTIVE",
                PasswordHasher.hash("pw-" + UUID.randomUUID()));
        insertUser(DISABLED_USER_ID, disabledUsername, "DISABLED",
                PasswordHasher.hash("pw-" + UUID.randomUUID()));

        jdbcTemplate.update(
                "INSERT INTO user_role (user_id, role_id) VALUES (?, ?)",
                CEO_USER_ID, CEO_ROLE_ID);
        jdbcTemplate.update(
                "INSERT INTO user_role (user_id, role_id) VALUES (?, ?)",
                STAFF_USER_ID, STAFF_ROLE_ID);
        jdbcTemplate.update(
                "INSERT INTO user_role (user_id, role_id) VALUES (?, ?)",
                INHERIT_USER_ID, INHERIT_ROLE_ID);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void loginWithWrongPasswordReturns401() throws Exception {
        MvcResult wrongPassword = loginRequest(staffUsername, "wrong-" + UUID.randomUUID());
        assertEquals(401, wrongPassword.getResponse().getStatus());
        Map<String, Object> body = json(wrongPassword);
        assertEquals("40100", body.get("code"));
        assertEquals("用户名或口令错误", body.get("message"));

        MvcResult unknownUser = loginRequest("nobody-" + UUID.randomUUID(), "any");
        assertEquals(401, unknownUser.getResponse().getStatus());
        assertEquals("40100", json(unknownUser).get("code"));

        MvcResult disabled = loginRequest(disabledUsername, "any");
        assertEquals(401, disabled.getResponse().getStatus());
        assertEquals("40100", json(disabled).get("code"));
    }

    @Test
    void loginSucceedsAndReturnsTokenWithRolesAndPermissions() throws Exception {
        MvcResult result = loginRequest(staffUsername, staffPassword);
        assertEquals(200, result.getResponse().getStatus());
        Map<String, Object> body = json(result);
        String token = String.valueOf(body.get("token"));
        assertFalse(token.isBlank());
        assertTrue(token.contains("."));
        assertEquals(STAFF_USER_ID, ((Number) body.get("userId")).longValue());
        assertEquals(staffUsername, body.get("username"));
        assertTrue(asStringList(body.get("roles")).contains(staffRoleCode));
        List<String> permissions = asStringList(body.get("permissions"));
        assertTrue(permissions.containsAll(List.of("doc:read", "task:read", "task:write")));
        assertFalse(permissions.contains("doc:distribute"));
        assertFalse(permissions.contains("doc:write"));
        long expiresAt = ((Number) body.get("expiresAt")).longValue();
        assertTrue(expiresAt > System.currentTimeMillis());
    }

    @Test
    void missingTokenReturns401() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andReturn();
        Map<String, Object> body = json(result);
        assertEquals("40100", body.get("code"));
        assertEquals("未登录或令牌无效", body.get("message"));
    }

    @Test
    void tamperedTokenReturns401() throws Exception {
        String token = loginToken(staffUsername, staffPassword);
        char first = token.charAt(0);
        char replacement = first == 'A' ? 'B' : 'A';
        String tampered = replacement + token.substring(1);

        MvcResult result = mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized())
                .andReturn();
        Map<String, Object> body = json(result);
        assertEquals("40100", body.get("code"));
        assertEquals("未登录或令牌无效", body.get("message"));
    }

    @Test
    void validTokenCanAccessMe() throws Exception {
        String token = loginToken(staffUsername, staffPassword);
        MvcResult result = mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        Map<String, Object> body = json(result);
        assertEquals(STAFF_USER_ID, ((Number) body.get("userId")).longValue());
        assertEquals(staffUsername, body.get("username"));
        assertTrue(asStringList(body.get("roles")).contains(staffRoleCode));
        List<String> permissions = asStringList(body.get("permissions"));
        assertTrue(permissions.contains("doc:read"));
        assertFalse(permissions.contains("doc:distribute"));
    }

    @Test
    void staffIsForbiddenOnDistributionAndShare() throws Exception {
        String token = loginToken(staffUsername, staffPassword);

        MvcResult share = mockMvc.perform(post("/api/documents/" + SHARE_DOC_ID + "/share")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andReturn();
        assertEquals("40304", json(share).get("code"));
        assertEquals("权限不足", json(share).get("message"));

        MvcResult distribute = mockMvc.perform(
                        post("/api/documents/" + SHARE_DOC_ID + "/distribute")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isForbidden())
                .andReturn();
        assertEquals("40304", json(distribute).get("code"));

        MvcResult distributionPath = mockMvc.perform(post("/api/distribution/990001")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andReturn();
        assertEquals("40304", json(distributionPath).get("code"));

        mockMvc.perform(get("/api/users/1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void ceoCanPassRbacOnDistributionAndShare() throws Exception {
        String token = loginToken(ceoUsername, ceoPassword);

        Map<String, Object> shareBody = new LinkedHashMap<>();
        shareBody.put("targetUserId", STAFF_USER_ID);
        shareBody.put("grantedBy", CEO_USER_ID);
        shareBody.put("expiresAt", null);
        MvcResult share = mockMvc.perform(post("/api/documents/" + SHARE_DOC_ID + "/share")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(shareBody)))
                .andReturn();
        assertEquals(200, share.getResponse().getStatus());
        assertNotNull(json(share).get("aclId"));

        MvcResult distributionPath = mockMvc.perform(post("/api/distribution/990001")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn();
        assertEquals(404, distributionPath.getResponse().getStatus());
        assertFalse(distributionPath.getResponse().getStatus() == 403);
    }

    @Test
    void roleInheritanceAppliesAndDeniedOverridesInheritedGrant() {
        RbacService.UserAccess access = rbacService.loadAccess(INHERIT_USER_ID);
        assertNotNull(access);
        assertEquals(List.of(inheritRoleCode), access.roles());
        assertTrue(access.permissions().contains("doc:read"));
        assertTrue(access.permissions().contains("doc:write"));
        assertTrue(access.permissions().contains("user:manage"));
        assertFalse(access.permissions().contains("doc:distribute"));

        RbacService.UserAccess staffAccess = rbacService.loadAccess(STAFF_USER_ID);
        assertEquals(List.of(staffRoleCode), staffAccess.roles());
        assertEquals(3, staffAccess.permissions().size());
    }

    private MvcResult loginRequest(String username, String password) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", password);
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn();
    }

    private String loginToken(String username, String password) throws Exception {
        MvcResult result = loginRequest(username, password);
        assertEquals(200, result.getResponse().getStatus());
        return String.valueOf(json(result).get("token"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, Map.class);
    }

    @SuppressWarnings("unchecked")
    private static List<String> asStringList(Object value) {
        return ((List<Object>) value).stream().map(String::valueOf).toList();
    }

    private void insertUser(Long id, String username, String status, String passwordHash) {
        jdbcTemplate.update(
                "INSERT INTO `user` (id, username, real_name, status, password_hash, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, NOW())",
                id, username, username, status, passwordHash);
    }

    private void cleanupOwnRows() {
        jdbcTemplate.update(
                "DELETE FROM `user` WHERE id IN (?, ?, ?, ?)",
                CEO_USER_ID, STAFF_USER_ID, INHERIT_USER_ID, DISABLED_USER_ID);
        jdbcTemplate.update(
                "DELETE FROM user_role WHERE user_id IN (?, ?, ?, ?)",
                CEO_USER_ID, STAFF_USER_ID, INHERIT_USER_ID, DISABLED_USER_ID);
        jdbcTemplate.update(
                "DELETE FROM role_permission WHERE role_id IN (?, ?, ?)",
                CEO_ROLE_ID, STAFF_ROLE_ID, INHERIT_ROLE_ID);
        jdbcTemplate.update(
                "DELETE FROM `role` WHERE id IN (?, ?, ?)",
                CEO_ROLE_ID, STAFF_ROLE_ID, INHERIT_ROLE_ID);
        jdbcTemplate.update(
                "DELETE FROM document_acl WHERE document_id = ? AND user_id = ?",
                SHARE_DOC_ID, STAFF_USER_ID);
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE target_type = 'DOCUMENT' AND target_id = ? "
                        + "AND operator_id = ?",
                SHARE_DOC_ID, CEO_USER_ID);
    }
}
