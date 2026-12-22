package com.worknexus.infra.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 存储装配：provider=minio 且凭据非空时用 MinIO，其余（stub/空）用内存实现。
 */
@Configuration
public class StorageConfig {

    @Value("${worknexus.storage.provider:stub}")
    private String provider;

    @Value("${worknexus.storage.endpoint:http://localhost:9000}")
    private String endpoint;

    @Value("${worknexus.storage.access-key:}")
    private String accessKey;

    @Value("${worknexus.storage.secret-key:}")
    private String secretKey;

    @Value("${worknexus.storage.bucket:worknexus}")
    private String bucket;

    @Bean
    public StorageService storageService() {
        if ("minio".equalsIgnoreCase(provider == null ? "" : provider.trim())) {
            if (isBlank(accessKey) || isBlank(secretKey)) {
                throw new IllegalStateException(
                        "provider=minio requires worknexus.storage.access-key/secret-key "
                                + "(MINIO_ROOT_USER/MINIO_ROOT_PASSWORD)");
            }
            return new MinioStorageService(endpoint, accessKey, secretKey, bucket);
        }
        return new InMemoryStorageService();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
