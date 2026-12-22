package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.distribution.ShareController;
import com.worknexus.common.ForbiddenException;
import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.distribution.AclService;
import com.worknexus.pipeline.distribution.DirectionChecker;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import({DirectionChecker.class, AclService.class})
class AclDirectionIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AclService aclService;

    @Autowired
    private DirectionChecker directionChecker;

    @Autowired
    private ShareController shareController;

    @BeforeEach
    void prepareFixture() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM document_acl");
        jdbcTemplate.update("DELETE FROM audit_log");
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
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
    }

    @Test
    void aclGrantExpireAndRevoke() {
        // 无到期时间：ACTIVE 且未过期
        Long permanentAclId = aclService.grant(103L, 1L, "READ_ONLY", 101L, null);
        assertNotNull(permanentAclId);
        assertTrue(aclService.hasExplicitGrant(103L, 1L));
        assertFalse(aclService.isExpired(permanentAclId));

        // 撤销后不再有显式授权
        aclService.revoke(permanentAclId);
        assertFalse(aclService.hasExplicitGrant(103L, 1L));
        Map<String, Object> revoked = jdbcTemplate.queryForMap(
                "SELECT status, revoked_at FROM document_acl WHERE id = ?", permanentAclId);
        assertEquals("REVOKED", revoked.get("status"));
        assertNotNull(revoked.get("revoked_at"));

        // 已过期：isExpired 为 true，且不再视为有效授权
        Long expiredAclId = aclService.grant(
                103L, 2L, "READ_ONLY", 101L, LocalDateTime.now().minusDays(1));
        assertTrue(aclService.isExpired(expiredAclId));
        assertFalse(aclService.hasExplicitGrant(103L, 2L));
    }

    @Test
    void directionCheckAndDirectionOf() {
        // staff -> boss：目标部门是源部门的严格祖先 -> 40303
        ForbiddenException upward = assertThrows(ForbiddenException.class,
                () -> directionChecker.checkDistributeDirection(103L, 101L));
        assertEquals("40303", upward.getCode());

        // boss -> staff：上级向下级放行，方向为 DOWNWARD
        assertDoesNotThrow(() -> directionChecker.checkDistributeDirection(101L, 103L));
        assertEquals("DOWNWARD", directionChecker.directionOf(101L, 103L));

        // peer -> boss：同部门，directionOf 为 PEER；
        // 按规则 5 的角色祖先判定（boss 的 CEO 是 peer 的 VP 的严格祖先）-> 40303
        assertEquals("PEER", directionChecker.directionOf(104L, 101L));
        ForbiddenException roleAncestor = assertThrows(ForbiddenException.class,
                () -> directionChecker.checkDistributeDirection(104L, 101L));
        assertEquals("40303", roleAncestor.getCode());

        // mid -> staff：目标部门 3 不是源部门 2 的祖先，目标角色 STAFF 也不是源角色 VP 的祖先 -> 放行
        assertDoesNotThrow(() -> directionChecker.checkDistributeDirection(102L, 103L));
        assertEquals("DOWNWARD", directionChecker.directionOf(102L, 103L));
    }

    @Test
    void shareShouldGrantAclAndWriteAuditLog() {
        TraceContext.set("t-share-1");

        Map<String, Object> result = shareController.share(
                1L, new ShareController.ShareRequest(103L, 101L, null));

        Object aclId = result.get("aclId");
        assertNotNull(aclId);

        Map<String, Object> aclRow = jdbcTemplate.queryForMap(
                "SELECT document_id, user_id, permission, granted_by, status, expires_at "
                        + "FROM document_acl WHERE id = ?",
                aclId);
        assertEquals(1L, ((Number) aclRow.get("document_id")).longValue());
        assertEquals(103L, ((Number) aclRow.get("user_id")).longValue());
        assertEquals("READ_ONLY", aclRow.get("permission"));
        assertEquals(101L, ((Number) aclRow.get("granted_by")).longValue());
        assertEquals("ACTIVE", aclRow.get("status"));
        assertTrue(aclRow.get("expires_at") == null);

        List<Map<String, Object>> auditRows = jdbcTemplate.queryForList(
                "SELECT operator_id, action, target_type, target_id, purpose, trace_id "
                        + "FROM audit_log WHERE action = 'SHARE_GRANT' AND trace_id = 't-share-1'");
        assertEquals(1, auditRows.size());
        Map<String, Object> audit = auditRows.get(0);
        assertEquals(101L, ((Number) audit.get("operator_id")).longValue());
        assertEquals("DOCUMENT", audit.get("target_type"));
        assertEquals(1L, ((Number) audit.get("target_id")).longValue());
        assertTrue(audit.get("purpose") == null);
    }

    private void insertUser(Long id, String username, Long deptId) {
        jdbcTemplate.update(
                "INSERT INTO `user` (id, username, real_name, dept_id, status, created_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', NOW())",
                id, username, username, deptId);
    }
}
