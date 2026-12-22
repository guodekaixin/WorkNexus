package com.worknexus.pipeline.agent;

import com.worknexus.domain.agent.TriggerReason;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * Agent 轨迹持久化：agent_run 主记录与 agent_step 每步 trace。
 */
@Repository
public class AgentTraceRepository {

    private final JdbcTemplate jdbcTemplate;

    public AgentTraceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insertRun(Long taskId, TriggerReason triggerReason, String planJson, int maxSteps) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO agent_run (task_id, trigger_reason, plan, max_steps, status, "
                            + "total_tokens, total_cost, started_at) "
                            + "VALUES (?, ?, ?, ?, 'RUNNING', 0, 0, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, taskId);
            ps.setString(2, triggerReason == null ? null : triggerReason.name());
            ps.setString(3, planJson);
            ps.setInt(4, maxSteps);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert agent_run did not return a generated key");
        }
        return key.longValue();
    }

    public void updateRun(Long runId, String status, int usedSteps, int totalTokens, BigDecimal totalCost) {
        jdbcTemplate.update(
                "UPDATE agent_run SET status = ?, used_steps = ?, total_tokens = ?, total_cost = ?, "
                        + "finished_at = NOW() WHERE id = ?",
                status, usedSteps, totalTokens, totalCost, runId);
    }

    public void insertStep(
            Long runId,
            int seq,
            String thought,
            String toolName,
            String toolArgsJson,
            String resultDigest,
            long durationMs) {
        int durationMsInt = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, durationMs));
        jdbcTemplate.update(
                "INSERT INTO agent_step (run_id, seq, thought, tool_name, tool_args, "
                        + "tool_result_digest, duration_ms, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                runId, seq, thought, toolName, toolArgsJson, resultDigest, durationMsInt);
    }
}
