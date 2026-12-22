package com.worknexus.pipeline.distribution;

import com.worknexus.common.ForbiddenException;
import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.AuditService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * 文档下发状态机：PENDING -> ACCEPTED / REJECTED，ACCEPTED -> REVOKED。
 * 负责方向校验、ACL 落点、副本复制、通知与审计。
 */
@Service
public class DistributionService {

    private static final String FORBIDDEN_DIRECTION_CODE = "40303";
    private static final String TARGET_TYPE_DOCUMENT = "DOCUMENT";

    private final JdbcTemplate jdbcTemplate;
    private final DirectionChecker directionChecker;
    private final AclService aclService;
    private final AuditService auditService;

    public DistributionService(
            JdbcTemplate jdbcTemplate,
            DirectionChecker directionChecker,
            AclService aclService,
            AuditService auditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.directionChecker = directionChecker;
        this.aclService = aclService;
        this.auditService = auditService;
    }

    public List<Long> distribute(
            Long sourceOwnerId,
            Long documentId,
            List<Long> targetUserIds,
            boolean withCopy,
            String traceId) {
        List<Long> ids = new ArrayList<>();
        if (targetUserIds == null) {
            return ids;
        }
        String effectiveTraceId = traceId != null ? traceId : TraceContext.current();
        for (Long targetUserId : targetUserIds) {
            try {
                directionChecker.checkDistributeDirection(sourceOwnerId, targetUserId);
            } catch (ForbiddenException ex) {
                if (FORBIDDEN_DIRECTION_CODE.equals(ex.getCode())) {
                    jdbcTemplate.update(
                            "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                                    + "trace_id, created_at) "
                                    + "VALUES (?, 'DISTRIBUTE_DIRECTION_DENIED', ?, ?, ?, NOW())",
                            sourceOwnerId, TARGET_TYPE_DOCUMENT, documentId, effectiveTraceId);
                }
                throw ex;
            }
            String direction = directionChecker.directionOf(sourceOwnerId, targetUserId);
            Long distributionId = insertDistribution(
                    documentId, sourceOwnerId, targetUserId, direction, withCopy, effectiveTraceId);
            insertNotification(
                    targetUserId,
                    "文档下发待确认",
                    distributionPayload(distributionId, documentId));
            auditService.record(
                    sourceOwnerId, "DISTRIBUTE_CREATE", TARGET_TYPE_DOCUMENT, documentId,
                    null, null, null);
            ids.add(distributionId);
        }
        return ids;
    }

    public void accept(Long distributionId, Long userId) {
        DistributionRow row = requireDistribution(distributionId);
        if (!row.targetUserId().equals(userId) || !"PENDING".equals(row.status())) {
            auditIllegalTransition(userId, row.documentId(), distributionId);
            throw new IllegalStateException(
                    "illegal distribution transition: accept id=" + distributionId
                            + " status=" + row.status());
        }
        jdbcTemplate.update(
                "UPDATE document_distribution SET status = 'ACCEPTED' WHERE id = ?",
                distributionId);

        Long aclId = aclService.grant(
                row.targetUserId(), row.documentId(), "READ_ONLY", row.sourceOwnerId(), null);
        jdbcTemplate.update(
                "UPDATE document_distribution SET acl_id = ? WHERE id = ?", aclId, distributionId);

        if (row.withCopy() == 1) {
            Long copyDocumentId = copyDocument(row.documentId());
            copyLatestDataRecord(row.documentId(), copyDocumentId);
            jdbcTemplate.update(
                    "UPDATE document_distribution SET copy_document_id = ? WHERE id = ?",
                    copyDocumentId, distributionId);
        }

        insertNotification(
                row.sourceOwnerId(),
                "对方已接收下发",
                distributionPayload(distributionId, row.documentId()));
        auditService.record(
                userId, "DISTRIBUTE_ACCEPT", TARGET_TYPE_DOCUMENT, row.documentId(),
                null, null, null);
    }

    public void reject(Long distributionId, Long userId) {
        DistributionRow row = requireDistribution(distributionId);
        if (!row.targetUserId().equals(userId) || !"PENDING".equals(row.status())) {
            auditIllegalTransition(userId, row.documentId(), distributionId);
            throw new IllegalStateException(
                    "illegal distribution transition: reject id=" + distributionId
                            + " status=" + row.status());
        }
        jdbcTemplate.update(
                "UPDATE document_distribution SET status = 'REJECTED' WHERE id = ?",
                distributionId);
        insertNotification(
                row.sourceOwnerId(),
                "对方已拒绝下发",
                distributionPayload(distributionId, row.documentId()));
        auditService.record(
                userId, "DISTRIBUTE_REJECT", TARGET_TYPE_DOCUMENT, row.documentId(),
                null, null, null);
    }

    public void revoke(Long distributionId, Long userId) {
        DistributionRow row = requireDistribution(distributionId);
        if (!"ACCEPTED".equals(row.status()) || !row.sourceOwnerId().equals(userId)) {
            auditIllegalTransition(userId, row.documentId(), distributionId);
            throw new IllegalStateException(
                    "illegal distribution transition: revoke id=" + distributionId
                            + " status=" + row.status());
        }
        jdbcTemplate.update(
                "UPDATE document_distribution SET status = 'REVOKED' WHERE id = ?",
                distributionId);
        if (row.aclId() != null) {
            aclService.revoke(row.aclId());
        }
        if (row.copyDocumentId() != null) {
            jdbcTemplate.update(
                    "UPDATE document SET status = 'REVOKED' WHERE id = ?", row.copyDocumentId());
        }
        insertNotification(
                row.targetUserId(),
                "下发授权已失效",
                distributionPayload(distributionId, row.documentId()));
        auditService.record(
                userId, "DISTRIBUTE_REVOKE", TARGET_TYPE_DOCUMENT, row.documentId(),
                null, null, null);
    }

    public List<Map<String, Object>> listMine(Long userId, String box) {
        String sql;
        if ("sent".equals(box)) {
            sql = "SELECT id, document_id, source_owner_id, target_user_id, direction, with_copy, "
                    + "copy_document_id, acl_id, status, created_at "
                    + "FROM document_distribution WHERE source_owner_id = ? ORDER BY id DESC";
        } else {
            sql = "SELECT id, document_id, source_owner_id, target_user_id, direction, with_copy, "
                    + "copy_document_id, acl_id, status, created_at "
                    + "FROM document_distribution WHERE target_user_id = ? ORDER BY id DESC";
        }
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", rs.getObject("id", Long.class));
            item.put("documentId", rs.getObject("document_id", Long.class));
            item.put("sourceOwnerId", rs.getObject("source_owner_id", Long.class));
            item.put("targetUserId", rs.getObject("target_user_id", Long.class));
            item.put("direction", rs.getString("direction"));
            item.put("withCopy", rs.getInt("with_copy") == 1);
            item.put("copyDocumentId", rs.getObject("copy_document_id", Long.class));
            item.put("aclId", rs.getObject("acl_id", Long.class));
            item.put("status", rs.getString("status"));
            item.put("createdAt", rs.getObject("created_at", LocalDateTime.class));
            return item;
        }, userId);
    }

    public Map<String, Object> view(Long documentId, Long userId) {
        if (!aclService.hasExplicitGrant(userId, documentId)) {
            throw new ForbiddenException("40302", "无只读访问授权");
        }
        List<Map<String, Object>> documents = jdbcTemplate.query(
                "SELECT id, title, doc_type, status, category_id, workspace_id "
                        + "FROM document WHERE id = ?",
                (rs, rowNum) -> {
                    Map<String, Object> doc = new LinkedHashMap<>();
                    doc.put("id", rs.getObject("id", Long.class));
                    doc.put("title", rs.getString("title"));
                    doc.put("docType", rs.getString("doc_type"));
                    doc.put("status", rs.getString("status"));
                    doc.put("categoryId", rs.getObject("category_id", Long.class));
                    doc.put("workspaceId", rs.getObject("workspace_id", Long.class));
                    return doc;
                },
                documentId);
        if (documents.isEmpty()) {
            throw new IllegalArgumentException("document not found: " + documentId);
        }
        Map<String, Object> result = new LinkedHashMap<>(documents.get(0));

        List<Map<String, Object>> records = jdbcTemplate.query(
                "SELECT id, payload, confidence FROM data_record "
                        + "WHERE document_id = ? AND is_latest = 1 ORDER BY id DESC LIMIT 1",
                (rs, rowNum) -> {
                    Map<String, Object> record = new LinkedHashMap<>();
                    record.put("id", rs.getObject("id", Long.class));
                    record.put("payload", rs.getString("payload"));
                    record.put("confidence", rs.getObject("confidence"));
                    return record;
                },
                documentId);
        if (!records.isEmpty()) {
            Map<String, Object> record = records.get(0);
            result.put("dataRecordId", record.get("id"));
            result.put("payload", record.get("payload"));
            result.put("confidence", record.get("confidence"));
        } else {
            result.put("dataRecordId", null);
            result.put("payload", null);
            result.put("confidence", null);
        }
        return result;
    }

    private Long insertDistribution(
            Long documentId,
            Long sourceOwnerId,
            Long targetUserId,
            String direction,
            boolean withCopy,
            String traceId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO document_distribution (document_id, source_owner_id, "
                            + "target_user_id, direction, with_copy, status, trace_id, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'PENDING', ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, documentId);
            ps.setLong(2, sourceOwnerId);
            ps.setLong(3, targetUserId);
            ps.setString(4, direction);
            ps.setInt(5, withCopy ? 1 : 0);
            ps.setString(6, traceId);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert document_distribution did not return a key");
        }
        return key.longValue();
    }

    private Long copyDocument(Long sourceDocumentId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT file_asset_id, workspace_id, doc_type, title, biz_year, biz_dept_id, "
                        + "category_id, confidence, created_at, updated_at "
                        + "FROM document WHERE id = ?",
                sourceDocumentId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("source document not found: " + sourceDocumentId);
        }
        Map<String, Object> source = rows.get(0);
        String sourceTitle = (String) source.get("title");
        String copyTitle = sourceTitle == null ? null : sourceTitle + " (副本)";

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO document (file_asset_id, workspace_id, doc_type, title, biz_year, "
                            + "biz_dept_id, status, category_id, confidence, created_at, "
                            + "updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, 'ARCHIVED', ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, source.get("file_asset_id"));
            ps.setObject(2, source.get("workspace_id"));
            ps.setString(3, (String) source.get("doc_type"));
            ps.setString(4, copyTitle);
            ps.setObject(5, source.get("biz_year"));
            ps.setObject(6, source.get("biz_dept_id"));
            ps.setObject(7, source.get("category_id"));
            ps.setObject(8, source.get("confidence"));
            setNullableTimestamp(ps, 9, source.get("created_at"));
            setNullableTimestamp(ps, 10, source.get("updated_at"));
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert copy document did not return a key");
        }
        return key.longValue();
    }

    private void copyLatestDataRecord(Long sourceDocumentId, Long copyDocumentId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT workspace_id, schema_code, payload, field_confidence, category_id, "
                        + "confidence, created_at FROM data_record "
                        + "WHERE document_id = ? AND is_latest = 1 ORDER BY id DESC LIMIT 1",
                sourceDocumentId);
        if (rows.isEmpty()) {
            return;
        }
        Map<String, Object> source = rows.get(0);
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO data_record (document_id, workspace_id, schema_code, payload, "
                            + "field_confidence, source_type, category_id, confidence, version, "
                            + "is_latest, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'DISTRIBUTED_COPY', ?, ?, 1, 1, ?)");
            ps.setLong(1, copyDocumentId);
            ps.setObject(2, source.get("workspace_id"));
            ps.setString(3, (String) source.get("schema_code"));
            Object payload = source.get("payload");
            if (payload == null) {
                ps.setNull(4, Types.VARCHAR);
            } else {
                ps.setString(4, String.valueOf(payload));
            }
            Object fieldConfidence = source.get("field_confidence");
            if (fieldConfidence == null) {
                ps.setNull(5, Types.VARCHAR);
            } else {
                ps.setString(5, String.valueOf(fieldConfidence));
            }
            ps.setObject(6, source.get("category_id"));
            ps.setObject(7, source.get("confidence"));
            setNullableTimestamp(ps, 8, source.get("created_at"));
            return ps;
        });
    }

    private void insertNotification(Long userId, String title, String payload) {
        jdbcTemplate.update(
                "INSERT INTO notification (user_id, type, title, payload, read_flag, created_at) "
                        + "VALUES (?, 'DISTRIBUTE', ?, ?, 0, NOW())",
                userId, title, payload);
    }

    private void auditIllegalTransition(Long userId, Long documentId, Long distributionId) {
        auditService.record(
                userId, "DISTRIBUTE_ILLEGAL_TRANSITION", TARGET_TYPE_DOCUMENT, documentId,
                null, "distributionId=" + distributionId, null);
    }

    private static String distributionPayload(Long distributionId, Long documentId) {
        return "{\"distributionId\":" + distributionId + ",\"documentId\":" + documentId + "}";
    }

    private static void setNullableTimestamp(
            PreparedStatement ps, int index, Object value) throws java.sql.SQLException {
        if (value == null) {
            ps.setNull(index, Types.TIMESTAMP);
        } else if (value instanceof Timestamp timestamp) {
            ps.setTimestamp(index, timestamp);
        } else if (value instanceof LocalDateTime dateTime) {
            ps.setTimestamp(index, Timestamp.valueOf(dateTime));
        } else {
            ps.setObject(index, value);
        }
    }

    private DistributionRow requireDistribution(Long distributionId) {
        List<DistributionRow> rows = jdbcTemplate.query(
                "SELECT id, document_id, source_owner_id, target_user_id, with_copy, "
                        + "copy_document_id, acl_id, status FROM document_distribution WHERE id = ?",
                (rs, rowNum) -> new DistributionRow(
                        rs.getObject("id", Long.class),
                        rs.getObject("document_id", Long.class),
                        rs.getObject("source_owner_id", Long.class),
                        rs.getObject("target_user_id", Long.class),
                        rs.getInt("with_copy"),
                        rs.getObject("copy_document_id", Long.class),
                        rs.getObject("acl_id", Long.class),
                        rs.getString("status")),
                distributionId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException(
                    "document_distribution not found: " + distributionId);
        }
        return rows.get(0);
    }

    private record DistributionRow(
            Long id,
            Long documentId,
            Long sourceOwnerId,
            Long targetUserId,
            int withCopy,
            Long copyDocumentId,
            Long aclId,
            String status) {
    }
}
