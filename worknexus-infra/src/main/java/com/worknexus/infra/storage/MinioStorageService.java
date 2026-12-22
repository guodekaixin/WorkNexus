package com.worknexus.infra.storage;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.http.Method;
import java.io.ByteArrayInputStream;
import java.io.InputStream;

/**
 * MinIO 对象存储实现：懒加载确保私有 bucket 存在，下载走预签名 URL。
 */
public class MinioStorageService implements StorageService {

    private final MinioClient client;
    private final String bucket;
    private volatile boolean bucketReady;

    public MinioStorageService(
            String endpoint, String accessKey, String secretKey, String bucket) {
        if (isBlank(endpoint)) {
            throw new IllegalStateException(
                    "MinIO storage config missing: worknexus.storage.endpoint (MINIO_ENDPOINT)");
        }
        if (isBlank(accessKey) || isBlank(secretKey)) {
            throw new IllegalStateException(
                    "MinIO storage config missing: worknexus.storage.access-key/secret-key "
                            + "(MINIO_ROOT_USER/MINIO_ROOT_PASSWORD)");
        }
        if (isBlank(bucket)) {
            throw new IllegalStateException(
                    "MinIO storage config missing: worknexus.storage.bucket (MINIO_BUCKET)");
        }
        this.bucket = bucket;
        this.client = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();
    }

    @Override
    public String put(String key, byte[] bytes, String contentType) {
        byte[] payload = bytes == null ? new byte[0] : bytes;
        ensureBucket();
        String effectiveContentType =
                contentType == null || contentType.isBlank()
                        ? "application/octet-stream"
                        : contentType;
        try {
            client.putObject(
                    PutObjectArgs.builder()
                            .bucket(bucket)
                            .object(key)
                            .stream(new ByteArrayInputStream(payload), payload.length, -1)
                            .contentType(effectiveContentType)
                            .build());
            return key;
        } catch (Exception ex) {
            throw new IllegalStateException("MinIO put failed for key " + key + ": " + ex.getMessage(), ex);
        }
    }

    @Override
    public String presignedGetUrl(String key, int expiresSeconds) {
        try {
            return client.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(bucket)
                            .object(key)
                            .expiry(expiresSeconds)
                            .build());
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "MinIO presigned url failed for key " + key + ": " + ex.getMessage(), ex);
        }
    }

    @Override
    public void delete(String key) {
        try {
            client.removeObject(
                    RemoveObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "MinIO delete failed for key " + key + ": " + ex.getMessage(), ex);
        }
    }

    @Override
    public boolean exists(String key) {
        try {
            client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
            return true;
        } catch (ErrorResponseException ex) {
            if (ex.response() != null && ex.response().code() == 404) {
                return false;
            }
            throw new IllegalStateException(
                    "MinIO stat failed for key " + key + ": " + ex.getMessage(), ex);
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "MinIO stat failed for key " + key + ": " + ex.getMessage(), ex);
        }
    }

    @Override
    public byte[] get(String key) {
        try (InputStream in =
                client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            return in.readAllBytes();
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "MinIO get failed for key " + key + ": " + ex.getMessage(), ex);
        }
    }

    private void ensureBucket() {
        if (bucketReady) {
            return;
        }
        synchronized (this) {
            if (bucketReady) {
                return;
            }
            try {
                boolean exists =
                        client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
                if (!exists) {
                    client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                }
                bucketReady = true;
            } catch (Exception ex) {
                throw new IllegalStateException(
                        "MinIO ensure bucket failed for " + bucket + ": " + ex.getMessage(), ex);
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
