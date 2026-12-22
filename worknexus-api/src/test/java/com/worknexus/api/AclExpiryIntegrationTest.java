package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.distribution.ShareController;
import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.distribution.AclExpiryService;
import com.worknexus.pipeline.distribution.AclService;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "acl.expiry.enabled=false")
class AclExpiryIntegrationTest {

    private static final DateTimeFormatter EXPIRES_AT_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ShareController shareController;

    @Autowired
    private AclExpiryService aclExpiryService;

    @Autowired
    private AclService aclService;

    @BeforeEach
    void prepareFixture() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM document_distribution");
        jdbcTemplate.update("DELETE FROM document_acl");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update(
                "INSERT INTO document (id, title, status, workspace_id, doc_type, "
                        + "created_at, updated_at) "
                        + "VALUES (1, 'ACL Expiry Demo', 'ARCHIVED', 1, 'PLAN', NOW(), NOW())");
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
    }

    @Test
    void expireDueGrantsMovesOnlyExpiredActiveRowsAndWritesAudit() {
        TraceContext.set("t-acl-expire");
        String pastExpiresAt = LocalDateTime.now().minusDays(1).format(EXPIRES_AT_FORMATTER);
        String futureExpiresAt = LocalDateTime.now().plusDays(1).format(EXPIRES_AT_FORMATTER);

        Map<String, Object> expiredGrant = shareController.share(
                1L, new ShareController.ShareRequest(103L, 101L, pastExpiresAt));
        Long expiredAclId = ((Number) expiredGrant.get("aclId")).longValue();
        Map<String, Object> activeGrant = shareController.share(
                1L, new ShareController.ShareRequest(104L, 101L, futureExpiresAt));
        Long activeAclId = ((Number) activeGrant.get("aclId")).longValue();

        assertEquals("ACTIVE", aclStatus(expiredAclId));
        assertEquals("ACTIVE", aclStatus(activeAclId));

        int expiredCount = aclExpiryService.expireDueGrants();
        assertEquals(1, expiredCount);

        Map<String, Object> expiredRow = aclRow(expiredAclId);
        assertEquals("EXPIRED", expiredRow.get("status"));
        assertNotNull(expiredRow.get("revoked_at"));
        Map<String, Object> activeRow = aclRow(activeAclId);
        assertEquals("ACTIVE", activeRow.get("status"));
        assertNull(activeRow.get("revoked_at"));

        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT operator_id, target_type, target_id, purpose, trace_id "
                        + "FROM audit_log WHERE action = 'ACL_EXPIRE'");
        assertEquals(1, audits.size());
        Map<String, Object> audit = audits.get(0);
        assertNull(audit.get("operator_id"));
        assertEquals("DOCUMENT", audit.get("target_type"));
        assertEquals(1L, ((Number) audit.get("target_id")).longValue());
        assertEquals("scheduled acl expiry", audit.get("purpose"));
        assertEquals("t-acl-expire", audit.get("trace_id"));

        assertFalse(aclService.hasExplicitGrant(103L, 1L));
        assertTrue(aclService.hasExplicitGrant(104L, 1L));

        assertEquals(0, aclExpiryService.expireDueGrants());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'ACL_EXPIRE'", Integer.class));
    }

    private Map<String, Object> aclRow(Long aclId) {
        return jdbcTemplate.queryForMap(
                "SELECT status, revoked_at FROM document_acl WHERE id = ?", aclId);
    }

    private String aclStatus(Long aclId) {
        return (String) aclRow(aclId).get("status");
    }
}
