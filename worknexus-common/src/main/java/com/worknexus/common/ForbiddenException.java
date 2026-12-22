package com.worknexus.common;

/**
 * 业务拒绝异常：携带错误码（如 40303 下发方向非法），由全局异常处理映射为 HTTP 403。
 */
public class ForbiddenException extends RuntimeException {

    private final String code;

    public ForbiddenException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
