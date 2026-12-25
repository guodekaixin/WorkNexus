package com.worknexus.api.common;

/**
 * 资源不存在或不属于当前用户（统一返回 404 40403，不泄露存在性）。
 */
public class ApiNotFoundException extends RuntimeException {

    public ApiNotFoundException(String message) {
        super(message);
    }
}
