package com.worknexus.api.distribution;

import com.worknexus.common.TraceContext;
import com.worknexus.pipeline.distribution.AclExpiryService;
import com.worknexus.pipeline.distribution.AclService;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 文档分享 REST 入口：把文档只读授权给指定个人（写入 ACL + 审计日志）。
 */
@RestController
@RequestMapping("/api/documents")
@Import({AclService.class, AclExpiryService.class})
public class ShareController {

    private static final DateTimeFormatter EXPIRES_AT_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AclService aclService;
    private final AclExpiryService aclExpiryService;
    private final JdbcTemplate jdbcTemplate;

    public ShareController(
            AclService aclService,
            AclExpiryService aclExpiryService,
            JdbcTemplate jdbcTemplate) {
        this.aclService = aclService;
        this.aclExpiryService = aclExpiryService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostMapping("/{id}/share")
    public Map<String, Object> share(
            @PathVariable("id") Long documentId, @RequestBody ShareRequest request) {
        LocalDateTime expiresAt = parseExpiresAt(request.expiresAt());
        Long aclId = aclService.grant(
                request.targetUserId(),
                documentId,
                "READ_ONLY",
                request.grantedBy(),
                expiresAt);
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                        + "purpose, trace_id, created_at) "
                        + "VALUES (?, 'SHARE_GRANT', 'DOCUMENT', ?, NULL, ?, NOW())",
                request.grantedBy(),
                documentId,
                TraceContext.current());
        return Map.of("aclId", aclId);
    }

    @PostMapping("/acl/expire")
    public Map<String, Object> expireAcl() {
        return Map.of("expiredCount", aclExpiryService.expireDueGrants());
    }

    private static LocalDateTime parseExpiresAt(String expiresAt) {
        if (expiresAt == null || expiresAt.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(expiresAt, EXPIRES_AT_FORMATTER);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("expiresAt must match yyyy-MM-dd HH:mm:ss");
        }
    }

    public record ShareRequest(Long targetUserId, Long grantedBy, String expiresAt) {
    }
}
