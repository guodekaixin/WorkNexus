package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.audit.TraceIdFilter;
import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.AuditService;
import com.worknexus.pipeline.MetricsService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@SpringBootTest
class GovernanceIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TraceIdFilter traceIdFilter;

    @Autowired
    private AuditService auditService;

    @Autowired
    private MetricsService metricsService;

    @BeforeEach
    void cleanTables() {
        TraceContext.clear();
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM agent_run");
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM process_task");
    }

    @AfterEach
    void clearContext() {
        TraceContext.clear();
    }

    @Test
    void traceIdFilterShouldUseHeaderAndCleanUp() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/audit-logs");
        request.addHeader("X-Trace-Id", "t-abc");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> insideChain = new AtomicReference<>();

        traceIdFilter.doFilter(request, response, (req, res) -> insideChain.set(TraceContext.current()));

        assertEquals("t-abc", response.getHeader("X-Trace-Id"));
        assertEquals("t-abc", insideChain.get());
        assertNull(TraceContext.current());
    }

    @Test
    void traceIdFilterShouldGenerateWhenHeaderMissing() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/audit-logs");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> insideChain = new AtomicReference<>();

        traceIdFilter.doFilter(request, response, (req, res) -> insideChain.set(TraceContext.current()));

        String generated = insideChain.get();
        assertNotNull(generated);
        assertTrue(!generated.isBlank());
        assertEquals(generated, response.getHeader("X-Trace-Id"));
        assertNull(TraceContext.current());
    }

    @Test
    void shouldRecordCrossScopeReadAuditLogWithTraceId() {
        TraceContext.set("t-audit-1");

        Long id = auditService.recordCrossScopeRead(1L, "DOCUMENT", 88L, "DEPT_TREE", "绩效面谈");
        assertNotNull(id);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT operator_id, action, target_type, target_id, data_scope, purpose, trace_id "
                        + "FROM audit_log WHERE id = ?",
                id);
        assertEquals(1L, ((Number) row.get("operator_id")).longValue());
        assertEquals("CROSS_SCOPE_READ", row.get("action"));
        assertEquals("DOCUMENT", row.get("target_type"));
        assertEquals(88L, ((Number) row.get("target_id")).longValue());
        assertEquals("DEPT_TREE", row.get("data_scope"));
        assertEquals("绩效面谈", row.get("purpose"));
        assertEquals("t-audit-1", row.get("trace_id"));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT created_at FROM audit_log WHERE id = ?", Object.class, id));

        List<Map<String, Object>> found = auditService.query("t-audit-1", null, null, null, null);
        assertEquals(1, found.size());
        Map<String, Object> hit = found.get(0);
        assertEquals(id, ((Number) hit.get("id")).longValue());
        assertEquals("CROSS_SCOPE_READ", hit.get("action"));
        assertEquals("绩效面谈", hit.get("purpose"));
        assertEquals("t-audit-1", hit.get("traceId"));

        int countBefore = countAll("audit_log");
        assertThrows(IllegalArgumentException.class,
                () -> auditService.recordCrossScopeRead(1L, "DOCUMENT", 88L, "DEPT_TREE", " "));
        assertThrows(IllegalArgumentException.class,
                () -> auditService.recordCrossScopeRead(1L, "DOCUMENT", 88L, "DEPT_TREE", null));
        assertEquals(countBefore, countAll("audit_log"));
    }

    @Test
    void shouldComputeEfficiencyMetrics() {
        jdbcTemplate.update(
                "INSERT INTO process_task (pipeline_code, status, started_at, finished_at) "
                        + "VALUES ('FULL_PIPELINE', 'DONE', "
                        + "'2026-01-01 10:00:00', '2026-01-01 10:00:10')");
        jdbcTemplate.update(
                "INSERT INTO process_task (pipeline_code, status, started_at, finished_at) "
                        + "VALUES ('FULL_PIPELINE', 'FAILED', "
                        + "'2026-01-01 10:00:00', '2026-01-01 10:00:20')");
        jdbcTemplate.update(
                "INSERT INTO review_queue (document_id, reason, status, created_at) "
                        + "VALUES (1, 'LOW_CONF', 'PENDING', NOW())");
        jdbcTemplate.update(
                "INSERT INTO agent_run (task_id, trigger_reason, status, total_tokens, total_cost, "
                        + "started_at, finished_at) VALUES "
                        + "(1, 'EXCEPTION', 'SUCCESS', 100, 0.0125, NOW(), NOW()), "
                        + "(1, 'EXCEPTION', 'ESCALATED', 50, 0.0035, NOW(), NOW())");

        Map<String, Object> metrics = metricsService.efficiency();

        assertEquals(2L, ((Number) metrics.get("totalTasks")).longValue());
        assertEquals(0.5, ((Number) metrics.get("successRate")).doubleValue(), 0.0001);
        assertEquals(1L, ((Number) metrics.get("reviewCount")).longValue());
        assertEquals(0.5, ((Number) metrics.get("reviewRate")).doubleValue(), 0.0001);
        assertEquals(2L, ((Number) metrics.get("agentRunCount")).longValue());
        assertEquals(1L, ((Number) metrics.get("agentSuccessCount")).longValue());
        assertEquals(0.5, ((Number) metrics.get("agentClosureRate")).doubleValue(), 0.0001);
        assertEquals(150L, ((Number) metrics.get("totalTokens")).longValue());
        assertEquals(0.016, ((Number) metrics.get("totalCost")).doubleValue(), 0.0001);
        assertEquals(20000L, ((Number) metrics.get("p95DurationMs")).longValue());
    }

    private int countAll(String table) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
