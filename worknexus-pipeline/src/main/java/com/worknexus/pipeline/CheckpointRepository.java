package com.worknexus.pipeline;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * pipeline_checkpoint 读写：payload_json 存 PipelineCheckpoint JSON，
 * save 按 task_id 覆盖写入，load 无记录时返回 null。
 */
@Component
public class CheckpointRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public CheckpointRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void save(Long taskId, PipelineCheckpoint checkpoint) {
        String payloadJson = objectMapper.writeValueAsString(checkpoint);
        jdbcTemplate.update(
                "INSERT INTO pipeline_checkpoint (task_id, payload_json, updated_at) "
                        + "VALUES (?, ?, NOW()) "
                        + "ON DUPLICATE KEY UPDATE payload_json = ?, updated_at = NOW()",
                taskId, payloadJson, payloadJson);
    }

    public PipelineCheckpoint load(Long taskId) {
        List<String> payloads = jdbcTemplate.queryForList(
                "SELECT payload_json FROM pipeline_checkpoint WHERE task_id = ?",
                String.class,
                taskId);
        if (payloads.isEmpty()) {
            return null;
        }
        return objectMapper.readValue(payloads.get(0), PipelineCheckpoint.class);
    }
}
