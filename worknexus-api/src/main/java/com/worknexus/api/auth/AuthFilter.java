package com.worknexus.api.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * 认证与 RBAC 过滤器：worknexus.auth.enabled=false 时直接放行；启用后拦截 /api/**。
 *
 * <p>放行：POST /api/auth/login、GET /api/bootstrap/state、POST /api/bootstrap/top-admin、
 * /actuator/**、/mcp；其余 /api/** 需有效 Bearer 令牌。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final AuthProperties properties;
    private final TokenService tokenService;
    private final RbacService rbacService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AuthFilter(
            AuthProperties properties,
            TokenService tokenService,
            RbacService rbacService) {
        this.properties = properties;
        this.tokenService = tokenService;
        this.rbacService = rbacService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!properties.isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        String path = request.getRequestURI();
        String method = request.getMethod();
        if (!isProtectedApi(path, method)) {
            filterChain.doFilter(request, response);
            return;
        }

        String header = request.getHeader(AUTHORIZATION_HEADER);
        if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            writeError(response, 401, "40100", "未登录或令牌无效");
            return;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        TokenService.AuthToken authToken = tokenService.verify(token);
        if (authToken == null) {
            writeError(response, 401, "40100", "未登录或令牌无效");
            return;
        }

        RbacService.UserAccess access = rbacService.loadAccess(authToken.userId());
        if (access == null) {
            writeError(response, 401, "40100", "未登录或令牌无效");
            return;
        }

        String requiredPermission = RbacPolicy.requiredPermission(method, path);
        if (requiredPermission != null && !access.hasPermission(requiredPermission)) {
            writeError(response, 403, "40304", "权限不足");
            return;
        }

        CurrentUser.set(authToken.userId());
        try {
            filterChain.doFilter(request, response);
        } finally {
            CurrentUser.clear();
        }
    }

    private static boolean isProtectedApi(String path, String method) {
        if (path == null || !(path.equals("/api") || path.startsWith("/api/"))) {
            return false;
        }
        if ("POST".equalsIgnoreCase(method) && "/api/auth/login".equals(path)) {
            return false;
        }
        if ("GET".equalsIgnoreCase(method) && "/api/bootstrap/state".equals(path)) {
            return false;
        }
        if ("POST".equalsIgnoreCase(method) && "/api/bootstrap/top-admin".equals(path)) {
            return false;
        }
        return true;
    }

    private void writeError(
            HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
