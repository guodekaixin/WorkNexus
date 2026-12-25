package com.worknexus.api.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 首次访问 bootstrap REST 入口：GET /api/bootstrap/state、POST /api/bootstrap/top-admin。
 */
@RestController
@RequestMapping("/api/bootstrap")
public class BootstrapController {

    private final BootstrapService bootstrapService;

    public BootstrapController(BootstrapService bootstrapService) {
        this.bootstrapService = bootstrapService;
    }

    @GetMapping("/state")
    public BootstrapService.BootstrapState state() {
        return bootstrapService.state();
    }

    @PostMapping("/top-admin")
    public BootstrapService.CreatedTopAdmin createTopAdmin(@RequestBody BootstrapRequest request) {
        return bootstrapService.createTopAdmin(request);
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<?> handleAuthException(AuthException ex) {
        return ResponseEntity.status(ex.getHttpStatus()).body(ex.toBody());
    }
}
