package com.worknexus.api.audit;

import com.worknexus.pipeline.AuditService;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计日志 REST 入口：查询审计记录、登记跨范围读取。
 */
@RestController
@RequestMapping("/api/audit-logs")
@Import(AuditService.class)
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    public List<Map<String, Object>> query(
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) Long operatorId,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) Long targetId,
            @RequestParam(required = false) Integer limit) {
        return auditService.query(traceId, operatorId, targetType, targetId, limit);
    }

    @PostMapping("/cross-scope-read")
    public Map<String, Object> recordCrossScopeRead(@RequestBody CrossScopeReadRequest request) {
        Long id = auditService.recordCrossScopeRead(
                request.operatorId(),
                request.targetType(),
                request.targetId(),
                request.dataScope(),
                request.purpose());
        return Map.of("id", id);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        String message = ex.getMessage() == null ? "" : ex.getMessage();
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    public record CrossScopeReadRequest(
            Long operatorId, String targetType, Long targetId, String dataScope, String purpose) {
    }
}
