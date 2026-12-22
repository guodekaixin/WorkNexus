package com.worknexus.pipeline;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 提效看板指标服务：任务完成率、复核率、Agent 闭环率、Token/成本与 P95 耗时。
 */
@Service
public class MetricsService {

    private final JdbcTemplate jdbcTemplate;

    public MetricsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> efficiency() {
        long totalTasks = queryLong("SELECT COUNT(*) FROM process_task");
        long doneTasks = queryLong("SELECT COUNT(*) FROM process_task WHERE status = 'DONE'");
        long reviewCount = queryLong("SELECT COUNT(*) FROM review_queue");

        long[] agentStats = jdbcTemplate.query(
                "SELECT COUNT(*) AS run_count, "
                        + "COALESCE(SUM(CASE WHEN status = 'SUCCESS' THEN 1 ELSE 0 END), 0) "
                        + "AS success_count, "
                        + "COALESCE(SUM(total_tokens), 0) AS total_tokens FROM agent_run",
                rs -> {
                    if (!rs.next()) {
                        return new long[] {0L, 0L, 0L};
                    }
                    return new long[] {
                            rs.getLong("run_count"),
                            rs.getLong("success_count"),
                            rs.getLong("total_tokens")
                    };
                });
        long agentRunCount = agentStats[0];
        long agentSuccessCount = agentStats[1];
        long totalTokens = agentStats[2];
        BigDecimal cost = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(total_cost), 0) FROM agent_run", BigDecimal.class);
        double totalCost = cost == null ? 0.0 : cost.doubleValue();

        List<Long> durationsMs = new ArrayList<>(jdbcTemplate.query(
                "SELECT TIMESTAMPDIFF(SECOND, started_at, finished_at) AS sec FROM process_task "
                        + "WHERE started_at IS NOT NULL AND finished_at IS NOT NULL",
                (rs, rowNum) -> rs.getLong("sec") * 1000L));
        Collections.sort(durationsMs);
        long p95DurationMs = 0L;
        if (!durationsMs.isEmpty()) {
            int idx = (int) Math.ceil(0.95 * durationsMs.size()) - 1;
            idx = Math.max(0, Math.min(idx, durationsMs.size() - 1));
            p95DurationMs = durationsMs.get(idx);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalTasks", totalTasks);
        result.put("successRate", ratio(doneTasks, totalTasks));
        result.put("reviewCount", reviewCount);
        result.put("reviewRate", ratio(reviewCount, totalTasks));
        result.put("agentRunCount", agentRunCount);
        result.put("agentSuccessCount", agentSuccessCount);
        result.put("agentClosureRate", ratio(agentSuccessCount, agentRunCount));
        result.put("totalTokens", totalTokens);
        result.put("totalCost", totalCost);
        result.put("p95DurationMs", p95DurationMs);
        return result;
    }

    private long queryLong(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private static double ratio(long numerator, long denominator) {
        return denominator == 0 ? 0.0 : (double) numerator / denominator;
    }
}
