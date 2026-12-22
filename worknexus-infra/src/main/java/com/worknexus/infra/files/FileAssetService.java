package com.worknexus.infra.files;

import com.worknexus.common.TraceContext;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.infra.storage.StorageService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 文件资产校验、预签名地址与文件访问审计。
 */
@Service
@Import(StorageConfig.class)
public class FileAssetService {

    private final JdbcTemplate jdbcTemplate;
    private final StorageService storageService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public FileAssetService(JdbcTemplate jdbcTemplate, StorageService storageService) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
    }

    public boolean existsWithObject(Long fileAssetId) {
        if (fileAssetId == null) {
            return false;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM file_asset WHERE id = ? "
                        + "AND object_key IS NOT NULL AND object_key <> ''",
                Integer.class,
                fileAssetId);
        return count != null && count > 0;
    }

    public void requireFileAsset(Long fileAssetId) {
        if (!existsWithObject(fileAssetId)) {
            throw new IllegalArgumentException(
                    "file_asset not found or has no stored object: " + fileAssetId);
        }
    }

    public String presignedUrl(Long fileAssetId, int expiresSeconds) {
        if (fileAssetId == null) {
            requireFileAsset(null);
        }
        List<String> objectKeys = jdbcTemplate.query(
                "SELECT object_key FROM file_asset WHERE id = ?",
                (rs, rowNum) -> rs.getString(1),
                fileAssetId);
        if (objectKeys.isEmpty() || objectKeys.get(0) == null || objectKeys.get(0).isEmpty()) {
            requireFileAsset(fileAssetId);
        }
        return storageService.presignedGetUrl(objectKeys.get(0), expiresSeconds);
    }

    public List<Long> extractFileAssetIds(String attachmentsJson) {
        if (attachmentsJson == null) {
            throw new IllegalArgumentException("attachmentsJson must be a JSON array");
        }
        Object parsed;
        try {
            parsed = objectMapper.readValue(attachmentsJson, Object.class);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("attachmentsJson must be a JSON array", ex);
        }
        if (!(parsed instanceof List<?> items)) {
            throw new IllegalArgumentException("attachmentsJson must be a JSON array");
        }
        List<Long> ids = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Number number) {
                ids.add(number.longValue());
            } else if (item instanceof Map<?, ?> map) {
                Object raw = map.get("fileAssetId");
                if (raw == null) {
                    raw = map.get("id");
                }
                if (raw instanceof Number number) {
                    ids.add(number.longValue());
                }
            }
            // 纯字符串为旧文件名格式，忽略
        }
        return ids;
    }

    public void auditFileAccess(Long operatorId, Long fileAssetId, String action) {
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, trace_id, created_at) "
                        + "VALUES (?, ?, 'FILE', ?, ?, NOW())",
                operatorId,
                action,
                fileAssetId,
                TraceContext.current());
    }
}
