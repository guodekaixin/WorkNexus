package com.worknexus.infra.storage;

/**
 * 对象存储抽象：原文件按 key 存取，下载走预签名 URL。
 */
public interface StorageService {

    String put(String key, byte[] bytes, String contentType);

    String presignedGetUrl(String key, int expiresSeconds);

    void delete(String key);

    boolean exists(String key);

    byte[] get(String key);
}
