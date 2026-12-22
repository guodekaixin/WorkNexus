package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.common.ForbiddenException;
import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.distribution.AclService;
import com.worknexus.pipeline.distribution.DistributionService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class DistributionIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DistributionService distributionService;

    @Autowired
    private AclService aclService;

    @BeforeEach
    void prepareFixture() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM document_distribution");
        jdbcTemplate.update("DELETE FROM document_acl");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM notification");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM user_role");
        jdbcTemplate.update("DELETE FROM `user`");
        jdbcTemplate.update("DELETE FROM role");
        jdbcTemplate.update("DELETE FROM dept");

        // dept 树：root(1) -> sub(2) -> leaf(3)
        jdbcTemplate.update("INSERT INTO dept (id, parent_id, name, sort) VALUES (1, NULL, 'root', 0)");
        jdbcTemplate.update("INSERT INTO dept (id, parent_id, name, sort) VALUES (2, 1, 'sub', 1)");
        jdbcTemplate.update("INSERT INTO dept (id, parent_id, name, sort) VALUES (3, 2, 'leaf', 2)");

        // role 树：CEO(1) -> VP(2) -> STAFF(3)
        jdbcTemplate.update(
                "INSERT INTO role (id, parent_id, code, name, data_scope) "
                        + "VALUES (1, NULL, 'CEO', '顶级CEO', 'ALL')");
        jdbcTemplate.update(
                "INSERT INTO role (id, parent_id, code, name, data_scope) "
                        + "VALUES (2, 1, 'VP', '分管副总', 'DEPT_TREE')");
        jdbcTemplate.update(
                "INSERT INTO role (id, parent_id, code, name, data_scope) "
                        + "VALUES (3, 2, 'STAFF', '普通员工', 'SELF')");

        // user：boss(101,dept=1,CEO)、mid(102,dept=2,VP)、staff(103,dept=3,STAFF)、peer(104,dept=1,VP)
        insertUser(101L, "boss", 1L);
        insertUser(102L, "mid", 2L);
        insertUser(103L, "staff", 3L);
        insertUser(104L, "peer", 1L);

        jdbcTemplate.update("INSERT INTO user_role (user_id, role_id) VALUES (101, 1)");
        jdbcTemplate.update("INSERT INTO user_role (user_id, role_id) VALUES (102, 2)");
        jdbcTemplate.update("INSERT INTO user_role (user_id, role_id) VALUES (103, 3)");
        jdbcTemplate.update("INSERT INTO user_role (user_id, role_id) VALUES (104, 2)");

        jdbcTemplate.update(
                "INSERT INTO document (id, title, status, workspace_id, doc_type, created_at, updated_at) "
                        + "VALUES (1, 'Q4 计划', 'ARCHIVED', 1, 'PLAN', NOW(), NOW())");
        jdbcTemplate.update(
                "INSERT INTO data_record (document_id, workspace_id, payload, source_type, "
                        + "is_latest, version, created_at) "
                        + "VALUES (1, 1, '{\"a\":1}', 'UPLOAD_DOC', 1, 1, NOW())");
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
    }

    @Test
    void fullLifecycleDistributeAcceptViewRevoke() {
        TraceContext.set("t-dist-a");

        List<Long> ids = distributionService.distribute(
                101L, 1L, List.of(103L), true, "t-dist-a");
        assertEquals(1, ids.size());
        Long distributionId = ids.get(0);

        Map<String, Object> pending = jdbcTemplate.queryForMap(
                "SELECT target_user_id, direction, with_copy, status, trace_id "
                        + "FROM document_distribution WHERE id = ?",
                distributionId);
        assertEquals(103L, ((Number) pending.get("target_user_id")).longValue());
        assertEquals("DOWNWARD", pending.get("direction"));
        assertEquals(1, ((Number) pending.get("with_copy")).intValue());
        assertEquals("PENDING", pending.get("status"));
        assertEquals("t-dist-a", pending.get("trace_id"));

        List<Map<String, Object>> targetNotifications = jdbcTemplate.queryForList(
                "SELECT title, JSON_UNQUOTE(JSON_EXTRACT(payload, '$.distributionId')) AS dist_id "
                        + "FROM notification WHERE user_id = 103 AND type = 'DISTRIBUTE'");
        assertEquals(1, targetNotifications.size());
        assertEquals("文档下发待确认", targetNotifications.get(0).get("title"));
        assertEquals(String.valueOf(distributionId),
                targetNotifications.get(0).get("dist_id"));

        distributionService.accept(distributionId, 103L);

        Map<String, Object> accepted = jdbcTemplate.queryForMap(
                "SELECT status, acl_id, copy_document_id FROM document_distribution WHERE id = ?",
                distributionId);
        assertEquals("ACCEPTED", accepted.get("status"));
        assertNotNull(accepted.get("acl_id"));
        assertNotNull(accepted.get("copy_document_id"));
        Long aclId = ((Number) accepted.get("acl_id")).longValue();
        Long copyDocumentId = ((Number) accepted.get("copy_document_id")).longValue();

        Map<String, Object> aclRow = jdbcTemplate.queryForMap(
                "SELECT user_id, document_id, permission, status FROM document_acl WHERE id = ?",
                aclId);
        assertEquals(103L, ((Number) aclRow.get("user_id")).longValue());
        assertEquals(1L, ((Number) aclRow.get("document_id")).longValue());
        assertEquals("READ_ONLY", aclRow.get("permission"));
        assertEquals("ACTIVE", aclRow.get("status"));

        Map<String, Object> copyDocument = jdbcTemplate.queryForMap(
                "SELECT title, status FROM document WHERE id = ?", copyDocumentId);
        assertEquals("Q4 计划 (副本)", copyDocument.get("title"));
        assertEquals("ARCHIVED", copyDocument.get("status"));
        Map<String, Object> copyRecord = jdbcTemplate.queryForMap(
                "SELECT source_type, version, is_latest, payload FROM data_record "
                        + "WHERE document_id = ?",
                copyDocumentId);
        assertEquals("DISTRIBUTED_COPY", copyRecord.get("source_type"));
        assertEquals(1, ((Number) copyRecord.get("version")).intValue());
        assertEquals(1, ((Number) copyRecord.get("is_latest")).intValue());

        List<Map<String, Object>> sourceNotifications = jdbcTemplate.queryForList(
                "SELECT title, JSON_UNQUOTE(JSON_EXTRACT(payload, '$.distributionId')) AS dist_id "
                        + "FROM notification WHERE user_id = 101 AND type = 'DISTRIBUTE'");
        assertEquals(1, sourceNotifications.size());
        assertTrue(String.valueOf(sourceNotifications.get(0).get("title")).contains("已接收"));
        assertEquals(String.valueOf(distributionId), sourceNotifications.get(0).get("dist_id"));

        Map<String, Object> view = distributionService.view(1L, 103L);
        assertEquals(1L, ((Number) view.get("id")).longValue());
        assertEquals("Q4 计划", view.get("title"));
        assertTrue(String.valueOf(view.get("payload")).contains("\"a\""));

        distributionService.revoke(distributionId, 101L);

        Map<String, Object> revoked = jdbcTemplate.queryForMap(
                "SELECT status FROM document_distribution WHERE id = ?", distributionId);
        assertEquals("REVOKED", revoked.get("status"));
        assertFalse(aclService.hasExplicitGrant(103L, 1L));
        Map<String, Object> revokedCopy = jdbcTemplate.queryForMap(
                "SELECT status FROM document WHERE id = ?", copyDocumentId);
        assertEquals("REVOKED", revokedCopy.get("status"));

        ForbiddenException denied = assertThrows(ForbiddenException.class,
                () -> distributionService.view(1L, 103L));
        assertEquals("40302", denied.getCode());

        List<String> actions = jdbcTemplate.queryForList(
                "SELECT action FROM audit_log WHERE trace_id = 't-dist-a'", String.class);
        assertTrue(actions.contains("DISTRIBUTE_CREATE"));
        assertTrue(actions.contains("DISTRIBUTE_ACCEPT"));
        assertTrue(actions.contains("DISTRIBUTE_REVOKE"));
    }

    @Test
    void distributeUpwardIsForbiddenAndAudited() {
        TraceContext.set("t-dist-b");

        ForbiddenException ex = assertThrows(ForbiddenException.class,
                () -> distributionService.distribute(103L, 1L, List.of(101L), false, "t-dist-b"));
        assertEquals("40303", ex.getCode());

        List<Map<String, Object>> deniedRows = jdbcTemplate.queryForList(
                "SELECT operator_id, target_type, target_id FROM audit_log "
                        + "WHERE action = 'DISTRIBUTE_DIRECTION_DENIED' AND trace_id = 't-dist-b'");
        assertEquals(1, deniedRows.size());
        assertEquals(103L, ((Number) deniedRows.get(0).get("operator_id")).longValue());
        assertEquals("DOCUMENT", deniedRows.get(0).get("target_type"));
        assertEquals(1L, ((Number) deniedRows.get(0).get("target_id")).longValue());

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_distribution", Integer.class);
        assertEquals(0, count);
    }

    @Test
    void rejectWritesNotificationAndNoAcl() {
        Long distributionId = distributionService.distribute(
                101L, 1L, List.of(102L), false, null).get(0);

        distributionService.reject(distributionId, 102L);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, acl_id FROM document_distribution WHERE id = ?", distributionId);
        assertEquals("REJECTED", row.get("status"));
        assertNull(row.get("acl_id"));

        Integer aclCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_acl", Integer.class);
        assertEquals(0, aclCount);

        List<Map<String, Object>> notifications = jdbcTemplate.queryForList(
                "SELECT title FROM notification WHERE user_id = 101 AND type = 'DISTRIBUTE'");
        assertEquals(1, notifications.size());
        assertTrue(String.valueOf(notifications.get(0).get("title")).contains("已拒绝"));

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'DISTRIBUTE_REJECT'",
                Integer.class);
        assertEquals(1, auditCount);
    }

    @Test
    void acceptAfterRejectIsIllegalTransition() {
        Long distributionId = distributionService.distribute(
                101L, 1L, List.of(102L), false, null).get(0);
        distributionService.reject(distributionId, 102L);

        assertThrows(IllegalStateException.class,
                () -> distributionService.accept(distributionId, 102L));

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'DISTRIBUTE_ILLEGAL_TRANSITION'",
                Integer.class);
        assertEquals(1, auditCount);
    }

    private void insertUser(Long id, String username, Long deptId) {
        jdbcTemplate.update(
                "INSERT INTO `user` (id, username, real_name, dept_id, status, created_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', NOW())",
                id, username, username, deptId);
    }
}
