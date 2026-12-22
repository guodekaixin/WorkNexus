package com.worknexus.pipeline.distribution;

import com.worknexus.common.TraceContext;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ACL 到期定时回收：把到期的 ACTIVE 授权批量置为 EXPIRED 并写审计。
 */
@Service
public class AclExpiryService {

    private static final Logger log = LoggerFactory.getLogger(AclExpiryService.class);

    private final JdbcTemplate jdbcTemplate;
    private final boolean enabled;

    public AclExpiryService(
            JdbcTemplate jdbcTemplate,
            @Value("${acl.expiry.enabled:true}") boolean enabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.enabled = enabled;
    }

    @Transactional
    public int expireDueGrants() {
        List<Map<String, Object>> due = jdbcTemplate.queryForList(
                "SELECT id, document_id, user_id FROM document_acl "
                        + "WHERE status = 'ACTIVE' AND expires_at IS NOT NULL AND expires_at <= NOW()");
        int updated = jdbcTemplate.update(
                "UPDATE document_acl SET status = 'EXPIRED', revoked_at = NOW() "
                        + "WHERE status = 'ACTIVE' AND expires_at IS NOT NULL AND expires_at <= NOW()");
        String traceId = TraceContext.current();
        for (Map<String, Object> row : due) {
            Long documentId = ((Number) row.get("document_id")).longValue();
            jdbcTemplate.update(
                    "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                            + "purpose, trace_id, created_at) "
                            + "VALUES (NULL, 'ACL_EXPIRE', 'DOCUMENT', ?, "
                            + "'scheduled acl expiry', ?, NOW())",
                    documentId,
                    traceId);
        }
        return updated;
    }

    @Scheduled(fixedDelayString = "${acl.expiry.scan-ms:60000}")
    public void scheduledExpire() {
        if (!enabled) {
            return;
        }
        try {
            int expiredCount = expireDueGrants();
            log.info("ACL expiry scan completed, expiredCount={}", expiredCount);
        } catch (Exception ex) {
            log.warn("ACL expiry scan failed", ex);
        }
    }
}
