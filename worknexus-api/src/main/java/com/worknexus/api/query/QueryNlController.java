package com.worknexus.api.query;

import com.worknexus.api.auth.AuthException;
import com.worknexus.api.auth.CurrentUser;
import com.worknexus.pipeline.AuditService;
import com.worknexus.pipeline.agent.ModelGatewayConfig;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 自然语言查询 REST 入口：一句话查数。
 */
@RestController
@RequestMapping("/api/query")
@Import({ModelGatewayConfig.class, AuditService.class})
public class QueryNlController {

    private final QueryNlService queryNlService;

    public QueryNlController(QueryNlService queryNlService) {
        this.queryNlService = queryNlService;
    }

    @PostMapping("/nl")
    public QueryNlService.QueryResult nlQuery(@RequestBody(required = false) NlRequest request) {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw AuthException.unauthenticated();
        }
        return queryNlService.nlQuery(userId, request == null ? null : request.question());
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<?> handleAuthException(AuthException ex) {
        return ResponseEntity.status(ex.getHttpStatus()).body(ex.toBody());
    }

    public record NlRequest(String question) {
    }
}
