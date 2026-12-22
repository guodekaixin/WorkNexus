package com.worknexus.pipeline;

import com.worknexus.infra.storage.StorageService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 流水线步骤快照：把各步输出/失败信息序列化为 UTF-8 JSON 文本，
 * 以内容寻址 key（snapshots/{taskId}/{step}-{sha256 前 12 位}.json）写入对象存储，
 * 并把 key 回写 task_step.snapshot_key，支持按任务+步骤读回最新快照。
 */
@Service
public class SnapshotService {

    private static final String SNAPSHOT_CONTENT_TYPE = "application/json; charset=utf-8";
    private static final int HASH_PREFIX_LENGTH = 12;

    private final JdbcTemplate jdbcTemplate;
    private final StorageService storageService;
    private final ObjectMapper objectMapper;

    public SnapshotService(
            JdbcTemplate jdbcTemplate,
            StorageService storageService,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
        this.objectMapper = objectMapper;
    }

    public String writeStepSnapshot(Long taskId, String stepName, Object output) {
        String content = serialize(taskId, stepName, "output", output);
        return putSnapshot(taskId, stepName, content);
    }

    public String writeFailureSnapshot(Long taskId, String stepName, String errorMessage) {
        String content = serialize(
                taskId, stepName, "error", errorMessage == null ? "" : errorMessage);
        return putSnapshot(taskId, stepName, content);
    }

    public String readSnapshot(Long taskId, String stepName) {
        String key = latestSnapshotKey(taskId, stepName);
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException(
                    "no snapshot for task " + taskId + " step " + stepName);
        }
        return new String(storageService.get(key), StandardCharsets.UTF_8);
    }

    public String keyOf(Long taskId, String stepName) {
        return latestSnapshotKey(taskId, stepName);
    }

    private String serialize(Long taskId, String stepName, String fieldName, Object value) {
        try {
            Map<String, Object> payload = Map.of(
                    "taskId", taskId,
                    "step", stepName,
                    fieldName, value);
            return objectMapper.writeValueAsString(payload);
        } catch (RuntimeException ex) {
            Map<String, Object> fallback = Map.of(
                    "taskId", taskId,
                    "step", stepName,
                    fieldName, String.valueOf(value));
            return objectMapper.writeValueAsString(fallback);
        }
    }

    private String putSnapshot(Long taskId, String stepName, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String key = "snapshots/" + taskId + "/" + stepName + "-"
                + sha256Hex(content).substring(0, HASH_PREFIX_LENGTH) + ".json";
        storageService.put(key, bytes, SNAPSHOT_CONTENT_TYPE);
        return key;
    }

    private String latestSnapshotKey(Long taskId, String stepName) {
        List<String> keys = jdbcTemplate.queryForList(
                "SELECT snapshot_key FROM task_step WHERE task_id = ? AND step_name = ? "
                        + "ORDER BY id DESC LIMIT 1",
                String.class, taskId, stepName);
        return keys.isEmpty() ? null : keys.get(0);
    }

    private static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
