package com.worknexus.infra.storage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 测试/本地 stub 用的内存对象存储，不持久化。
 */
public class InMemoryStorageService implements StorageService {

    private final Map<String, byte[]> store = new ConcurrentHashMap<>();

    @Override
    public String put(String key, byte[] bytes, String contentType) {
        store.put(key, bytes == null ? new byte[0] : bytes.clone());
        return key;
    }

    @Override
    public String presignedGetUrl(String key, int expiresSeconds) {
        return "/api/files/in-memory/" + key + "?expires=" + expiresSeconds;
    }

    @Override
    public void delete(String key) {
        store.remove(key);
    }

    @Override
    public boolean exists(String key) {
        return store.containsKey(key);
    }

    @Override
    public byte[] get(String key) {
        byte[] bytes = store.get(key);
        return bytes == null ? null : bytes.clone();
    }
}
