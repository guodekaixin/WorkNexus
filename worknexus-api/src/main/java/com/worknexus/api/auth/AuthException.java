package com.worknexus.api.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 鉴权异常：携带 HTTP 状态码与统一响应体 code/message。
 */
public class AuthException extends RuntimeException {

    private final int httpStatus;
    private final String code;

    public AuthException(int httpStatus, String code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> toBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", getMessage());
        return body;
    }

    public static AuthException invalidCredentials() {
        return new AuthException(
                HttpStatus.UNAUTHORIZED.value(), "40100", "用户名或口令错误");
    }

    public static AuthException unauthenticated() {
        return new AuthException(
                HttpStatus.UNAUTHORIZED.value(), "40100", "未登录或令牌无效");
    }

    public static AuthException forbidden() {
        return new AuthException(
                HttpStatus.FORBIDDEN.value(), "40304", "权限不足");
    }
}
