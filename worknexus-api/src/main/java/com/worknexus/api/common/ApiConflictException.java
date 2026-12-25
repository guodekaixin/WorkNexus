package com.worknexus.api.common;

/**
 * 资源状态冲突（统一返回 409 40902）。
 */
public class ApiConflictException extends RuntimeException {

    public ApiConflictException(String message) {
        super(message);
    }
}
