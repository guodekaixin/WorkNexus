package com.worknexus.api.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录鉴权 REST 入口：POST /api/auth/login、GET /api/auth/me。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public AuthService.LoginResult login(@RequestBody LoginRequest request) {
        if (request == null) {
            throw AuthException.invalidCredentials();
        }
        return authService.login(request.username(), request.password());
    }

    @GetMapping("/me")
    public AuthService.Profile me() {
        return authService.currentProfile();
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<?> handleAuthException(AuthException ex) {
        return ResponseEntity.status(ex.getHttpStatus()).body(ex.toBody());
    }

    public record LoginRequest(String username, String password) {
    }
}
