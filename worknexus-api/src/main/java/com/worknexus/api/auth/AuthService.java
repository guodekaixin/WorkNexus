package com.worknexus.api.auth;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 登录与当前用户查询服务。
 */
@Service
public class AuthService {

    private final JdbcTemplate jdbcTemplate;
    private final TokenService tokenService;
    private final RbacService rbacService;

    public AuthService(
            JdbcTemplate jdbcTemplate,
            TokenService tokenService,
            RbacService rbacService) {
        this.jdbcTemplate = jdbcTemplate;
        this.tokenService = tokenService;
        this.rbacService = rbacService;
    }

    public LoginResult login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw AuthException.invalidCredentials();
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, username, password_hash FROM `user` "
                        + "WHERE username = ? AND status = 'ACTIVE'",
                username);
        if (rows.isEmpty()) {
            throw AuthException.invalidCredentials();
        }
        Map<String, Object> row = rows.get(0);
        Object hashObj = row.get("password_hash");
        String passwordHash = hashObj == null ? null : String.valueOf(hashObj);
        if (!PasswordHasher.verify(password, passwordHash)) {
            throw AuthException.invalidCredentials();
        }
        Long userId = ((Number) row.get("id")).longValue();
        RbacService.UserAccess access = rbacService.loadAccess(userId);
        if (access == null) {
            throw AuthException.invalidCredentials();
        }
        TokenService.IssuedToken issued = tokenService.issue(userId, access.username());
        return new LoginResult(
                issued.token(),
                userId,
                access.username(),
                access.roles(),
                access.permissions(),
                issued.expiresAt(),
                access.tier());
    }

    public Profile currentProfile() {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw AuthException.unauthenticated();
        }
        RbacService.UserAccess access = rbacService.loadAccess(userId);
        if (access == null) {
            throw AuthException.unauthenticated();
        }
        return new Profile(
                access.userId(),
                access.username(),
                access.roles(),
                access.permissions(),
                access.tier());
    }

    public record LoginResult(
            String token,
            Long userId,
            String username,
            List<String> roles,
            List<String> permissions,
            long expiresAt,
            String tier) {
    }

    public record Profile(
            Long userId,
            String username,
            List<String> roles,
            List<String> permissions,
            String tier) {
    }
}
