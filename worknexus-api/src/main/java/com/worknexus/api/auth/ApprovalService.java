package com.worknexus.api.auth;

import com.worknexus.common.TraceContext;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 审批服务：任意已登录用户提交申请，顶级账户审批。
 */
@Service
public class ApprovalService {

    private static final Set<String> APPLY_TYPES = Set.of("ROLE", "DEPT", "POSITION");
    private static final Set<String> DECISIONS = Set.of("APPROVED", "REJECTED");
    private static final String STATUS_PENDING = "PENDING";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ApprovalService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public ApprovalItem submit(Long applicantId, String applyType, Object payload) {
        if (applicantId == null) {
            throw new IllegalArgumentException("未登录");
        }
        if (applyType == null || !APPLY_TYPES.contains(applyType)) {
            throw new IllegalArgumentException("applyType 只能为 ROLE/DEPT/POSITION");
        }
        String payloadJson = payload == null ? "null" : objectMapper.writeValueAsString(payload);
        Long approverId = findTopAdminId();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO approval (apply_type, applicant_id, approver_id, payload, "
                            + "status, created_at) VALUES (?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, applyType);
            ps.setLong(2, applicantId);
            if (approverId == null) {
                ps.setNull(3, java.sql.Types.BIGINT);
            } else {
                ps.setLong(3, approverId);
            }
            ps.setString(4, payloadJson);
            ps.setString(5, STATUS_PENDING);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert approval did not return a generated key");
        }
        return requireById(key.longValue());
    }

    @Transactional
    public ApprovalItem decide(Long operatorId, Long approvalId, String decision) {
        if (operatorId == null) {
            throw new IllegalArgumentException("未登录");
        }
        if (decision == null || !DECISIONS.contains(decision)) {
            throw new IllegalArgumentException("decision 只能为 APPROVED 或 REJECTED");
        }
        if (approvalId == null) {
            throw new IllegalArgumentException("审批单 ID 不能为空");
        }
        List<String> statuses = jdbcTemplate.queryForList(
                "SELECT status FROM approval WHERE id = ?", String.class, approvalId);
        if (statuses.isEmpty() || !STATUS_PENDING.equals(statuses.get(0))) {
            throw new IllegalArgumentException("审批单不存在或已处理: " + approvalId);
        }
        int updated = jdbcTemplate.update(
                "UPDATE approval SET status = ?, handled_at = NOW(), approver_id = ? "
                        + "WHERE id = ? AND status = ?",
                decision, operatorId, approvalId, STATUS_PENDING);
        if (updated == 0) {
            throw new IllegalArgumentException("审批单不存在或已处理: " + approvalId);
        }
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, data_scope, "
                        + "purpose, trace_id, created_at) "
                        + "VALUES (?, 'TOP_DECIDE_APPROVAL', 'APPROVAL', ?, 'ALL', ?, ?, NOW())",
                operatorId, approvalId, "顶级审批 " + decision, TraceContext.current());
        return requireById(approvalId);
    }

    public List<ApprovalItem> listAll() {
        return jdbcTemplate.query(
                "SELECT id, apply_type, applicant_id, approver_id, payload, status, "
                        + "created_at, handled_at FROM approval ORDER BY id DESC",
                (rs, rowNum) -> new ApprovalItem(
                        rs.getLong("id"),
                        rs.getString("apply_type"),
                        nullableLong(rs, "applicant_id"),
                        nullableLong(rs, "approver_id"),
                        parsePayload(rs.getString("payload")),
                        rs.getString("status"),
                        toLocalDateTime(rs.getTimestamp("created_at")),
                        toLocalDateTime(rs.getTimestamp("handled_at"))));
    }

    private ApprovalItem requireById(Long approvalId) {
        List<ApprovalItem> items = jdbcTemplate.query(
                "SELECT id, apply_type, applicant_id, approver_id, payload, status, "
                        + "created_at, handled_at FROM approval WHERE id = ?",
                (rs, rowNum) -> new ApprovalItem(
                        rs.getLong("id"),
                        rs.getString("apply_type"),
                        nullableLong(rs, "applicant_id"),
                        nullableLong(rs, "approver_id"),
                        parsePayload(rs.getString("payload")),
                        rs.getString("status"),
                        toLocalDateTime(rs.getTimestamp("created_at")),
                        toLocalDateTime(rs.getTimestamp("handled_at"))),
                approvalId);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("审批单不存在: " + approvalId);
        }
        return items.get(0);
    }

    private Long findTopAdminId() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM `user` WHERE is_top_admin = 1 ORDER BY id LIMIT 1", Long.class);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private Object parsePayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(payload, Object.class);
        } catch (Exception ex) {
            return payload;
        }
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    public record ApprovalItem(
            Long id,
            String applyType,
            Long applicantId,
            Long approverId,
            Object payload,
            String status,
            LocalDateTime createdAt,
            LocalDateTime handledAt) {
    }
}
