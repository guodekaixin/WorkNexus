package com.worknexus.pipeline;

import com.worknexus.common.TraceContext;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * 审计日志服务：记录操作轨迹、跨范围读取审计与条件查询。
 */
@Service
public class AuditService {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    private final JdbcTemplate jdbcTemplate;

    public AuditService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long record(
            Long operatorId,
            String action,
            String targetType,
            Long targetId,
            String dataScope,
            String purpose,
            String ip) {
        String traceId = TraceContext.current();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                            + "data_scope, purpose, ip, trace_id, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, operatorId);
            ps.setString(2, action);
            ps.setString(3, targetType);
            ps.setObject(4, targetId);
            ps.setString(5, dataScope);
            ps.setString(6, purpose);
            ps.setString(7, ip);
            ps.setString(8, traceId);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? null : key.longValue();
    }

    public Long recordCrossScopeRead(
            Long operatorId,
            String targetType,
            Long targetId,
            String dataScope,
            String purpose) {
        if (purpose == null || purpose.isBlank()) {
            throw new IllegalArgumentException("purpose is required");
        }
        return record(operatorId, "CROSS_SCOPE_READ", targetType, targetId, dataScope, purpose, null);
    }

    public List<Map<String, Object>> query(
            String traceId,
            Long operatorId,
            String targetType,
            Long targetId,
            Integer limit) {
        int effectiveLimit = limit == null ? DEFAULT_LIMIT : Math.min(Math.max(limit, 1), MAX_LIMIT);
        StringBuilder sql = new StringBuilder(
                "SELECT id, operator_id, action, target_type, target_id, data_scope, "
                        + "purpose, trace_id FROM audit_log WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (traceId != null && !traceId.isBlank()) {
            sql.append(" AND trace_id = ?");
            args.add(traceId);
        }
        if (operatorId != null) {
            sql.append(" AND operator_id = ?");
            args.add(operatorId);
        }
        if (targetType != null && !targetType.isBlank()) {
            sql.append(" AND target_type = ?");
            args.add(targetType);
        }
        if (targetId != null) {
            sql.append(" AND target_id = ?");
            args.add(targetId);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(effectiveLimit);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getObject("id", Long.class));
            row.put("operatorId", rs.getObject("operator_id", Long.class));
            row.put("action", rs.getString("action"));
            row.put("targetType", rs.getString("target_type"));
            row.put("targetId", rs.getObject("target_id", Long.class));
            row.put("dataScope", rs.getString("data_scope"));
            row.put("purpose", rs.getString("purpose"));
            row.put("traceId", rs.getString("trace_id"));
            return row;
        }, args.toArray());
    }
}
