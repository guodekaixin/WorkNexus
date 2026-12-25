package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"worknexus.auth.enabled=true"})
@AutoConfigureMockMvc
class BootstrapIntegrationTest {

    private static final long TEST_ID_BASE = 991001L;
    private static final String TEST_USERNAME_PREFIX = "f2admin_";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String suffix;
    private String adminUsername;
    private String adminPassword;

    @BeforeEach
    void setUp() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        adminUsername = TEST_USERNAME_PREFIX + suffix;
        adminPassword = "pw-" + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void stateIsNotInitializedWhenNoTopAdminExists() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/bootstrap/state")).andReturn();
        assertEquals(200, result.getResponse().getStatus());
        Map<String, Object> body = json(result);
        assertEquals(Boolean.FALSE, body.get("initialized"));
        assertEquals(Boolean.FALSE, body.get("topAdminExists"));
    }

    @Test
    void createTopAdminPersistsUserRoleAndAudit() throws Exception {
        MvcResult result = createTopAdminRequest(adminUsername, adminPassword, "顶级管理员");
        assertEquals(200, result.getResponse().getStatus());
        Map<String, Object> body = json(result);
        long userId = ((Number) body.get("userId")).longValue();
        assertTrue(userId > 0);
        assertEquals(adminUsername, body.get("username"));
        assertEquals(List.of("CEO"), asStringList(body.get("roles")));
        assertFalse(body.containsKey("password"));
        assertFalse(body.containsKey("passwordHash"));
        assertFalse(body.containsKey("password_hash"));
        assertFalse(result.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .contains(adminPassword));

        Map<String, Object> userRow = jdbcTemplate.queryForMap(
                "SELECT username, status, password_hash, is_top_admin FROM `user` WHERE id = ?",
                userId);
        assertEquals(adminUsername, userRow.get("username"));
        assertEquals("ACTIVE", userRow.get("status"));
        Object topFlag = userRow.get("is_top_admin");
        if (topFlag instanceof Boolean boolFlag) {
            assertTrue(boolFlag);
        } else {
            assertEquals(1, ((Number) topFlag).intValue());
        }
        Object passwordHash = userRow.get("password_hash");
        assertNotNull(passwordHash);
        assertFalse(String.valueOf(passwordHash).isBlank());
        assertFalse(adminPassword.equals(String.valueOf(passwordHash)));
        assertTrue(PasswordHasher.verify(adminPassword, String.valueOf(passwordHash)));

        Integer ceoBindings = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_role ur JOIN role r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.code = 'CEO' AND r.data_scope = 'ALL'",
                Integer.class, userId);
        assertEquals(1, ceoBindings);

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'TOP_ADMIN_CREATED' "
                        + "AND target_type = 'USER' AND target_id = ?",
                Integer.class, userId);
        assertEquals(1, auditCount);

        MvcResult stateResult = mockMvc.perform(get("/api/bootstrap/state")).andReturn();
        assertEquals(200, stateResult.getResponse().getStatus());
        Map<String, Object> stateBody = json(stateResult);
        assertEquals(Boolean.TRUE, stateBody.get("initialized"));
        assertEquals(Boolean.TRUE, stateBody.get("topAdminExists"));
    }

    @Test
    void secondCreateReturns409AndCode40901() throws Exception {
        MvcResult first = createTopAdminRequest(adminUsername, adminPassword, null);
        assertEquals(200, first.getResponse().getStatus());

        String secondUsername = TEST_USERNAME_PREFIX + "second_" + suffix;
        MvcResult second = createTopAdminRequest(secondUsername, "pw-" + UUID.randomUUID(), null);
        assertEquals(409, second.getResponse().getStatus());
        Map<String, Object> body = json(second);
        assertEquals("40901", body.get("code"));
        assertEquals("顶级账户已存在", body.get("message"));
    }

    @Test
    void createdTopAdminCanLoginAndStateBecomesInitialized() throws Exception {
        MvcResult created = createTopAdminRequest(adminUsername, adminPassword, null);
        assertEquals(200, created.getResponse().getStatus());

        MvcResult stateResult = mockMvc.perform(get("/api/bootstrap/state")).andReturn();
        assertEquals(200, stateResult.getResponse().getStatus());
        assertEquals(Boolean.TRUE, json(stateResult).get("initialized"));

        Map<String, Object> loginPayload = new LinkedHashMap<>();
        loginPayload.put("username", adminUsername);
        loginPayload.put("password", adminPassword);
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginPayload)))
                .andReturn();
        assertEquals(200, login.getResponse().getStatus());
        Map<String, Object> loginBody = json(login);
        Object token = loginBody.get("token");
        assertNotNull(token);
        assertFalse(String.valueOf(token).isBlank());
        assertTrue(asStringList(loginBody.get("roles")).contains("CEO"));
    }

    @Test
    void databaseRejectsSecondTopAdminViaUniqueIndex() throws Exception {
        MvcResult created = createTopAdminRequest(adminUsername, adminPassword, null);
        assertEquals(200, created.getResponse().getStatus());

        String dupUsername = TEST_USERNAME_PREFIX + "dup_" + suffix;
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO `user` (id, username, real_name, status, password_hash, "
                        + "is_top_admin, created_at) VALUES (?, ?, 'dup', 'ACTIVE', ?, 1, NOW())",
                TEST_ID_BASE, dupUsername, PasswordHasher.hash("pw-" + UUID.randomUUID())));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE is_top_admin = 1", Integer.class));
    }

    @Test
    void invalidTopAdminPayloadReturns400() throws Exception {
        MvcResult result = createTopAdminRequest(adminUsername, "short", null);
        assertEquals(400, result.getResponse().getStatus());
        Map<String, Object> body = json(result);
        assertEquals("40001", body.get("code"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE is_top_admin = 1", Integer.class));
    }

    private MvcResult createTopAdminRequest(String username, String password, String realName)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", password);
        if (realName != null) {
            payload.put("realName", realName);
        }
        return mockMvc.perform(post("/api/bootstrap/top-admin")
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
    private static List<String> asStringList(Object value) {
        return ((List<Object>) value).stream().map(String::valueOf).toList();
    }

    private void cleanupOwnRows() {
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM `user` WHERE username LIKE ? OR id >= ?",
                Long.class, TEST_USERNAME_PREFIX + "%", TEST_ID_BASE);
        for (Long userId : userIds) {
            jdbcTemplate.update("DELETE FROM user_role WHERE user_id = ?", userId);
            jdbcTemplate.update(
                    "DELETE FROM audit_log WHERE action = 'TOP_ADMIN_CREATED' "
                            + "AND target_type = 'USER' AND target_id = ?",
                    userId);
            jdbcTemplate.update("DELETE FROM `user` WHERE id = ?", userId);
        }
    }
}
