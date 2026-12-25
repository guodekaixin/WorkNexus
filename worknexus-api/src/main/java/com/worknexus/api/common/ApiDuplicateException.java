package com.worknexus.api.common;

/**
 * 名称重复或存在关联引用，不允许创建/删除（统一返回 409 40903）。
 */
public class ApiDuplicateException extends RuntimeException {

    public ApiDuplicateException(String message) {
        super(message);
    }
}
