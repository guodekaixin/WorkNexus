package com.worknexus.pipeline.distribution;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * 资源级 ACL 服务：文档级显式授权给个人，支持到期回收与撤销。
 */
@Service
public class AclService {

    private final JdbcTemplate jdbcTemplate;

    public AclService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long grant(
            Long userId,
            Long documentId,
            String permission,
            Long grantedBy,
            LocalDateTime expiresAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO document_acl (document_id, user_id, permission, granted_by, "
                            + "expires_at, status, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'ACTIVE', NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, documentId);
            ps.setObject(2, userId);
            ps.setString(3, permission);
            if (grantedBy == null) {
                ps.setNull(4, Types.BIGINT);
            } else {
                ps.setLong(4, grantedBy);
            }
            if (expiresAt == null) {
                ps.setNull(5, Types.TIMESTAMP);
            } else {
                ps.setTimestamp(5, Timestamp.valueOf(expiresAt));
            }
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert document_acl did not return a generated key");
        }
        return key.longValue();
    }

    public void revoke(Long aclId) {
        jdbcTemplate.update(
                "UPDATE document_acl SET status = 'REVOKED', revoked_at = NOW() WHERE id = ?",
                aclId);
    }

    public boolean hasExplicitGrant(Long userId, Long documentId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_acl "
                        + "WHERE user_id = ? AND document_id = ? AND status = 'ACTIVE' "
                        + "AND (expires_at IS NULL OR expires_at > NOW())",
                Integer.class, userId, documentId);
        return count != null && count > 0;
    }

    public boolean isExpired(Long aclId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_acl "
                        + "WHERE id = ? AND expires_at IS NOT NULL AND expires_at <= NOW()",
                Integer.class, aclId);
        return count != null && count > 0;
    }
}
