package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.PipelineOrchestrator;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 锁定主线 2B 触发样本：payloadJson 中 doc_type 为数字 123，VALIDATE 失败后
 * 走 Agent EXCEPTION 补救分支并落 agent_run/agent_step 与 VALIDATE 快照。
 */
@SpringBootTest
class AgentRemediationIntegrationTest {

    private static final String INVALID_DOC_TYPE_PAYLOAD = "{\"doc_type\":123,\"amount\":7}";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM agent_step");
        jdbcTemplate.update("DELETE FROM agent_run");
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM archive_record");
        jdbcTemplate.update("DELETE FROM process_task");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM category");
    }

    @Test
    void shouldTriggerExceptionRemediationForNonStringDocType() {
        String traceId = UUID.randomUUID().toString();
        ImportRequest req = new ImportRequest(
                99006L, 1017L, "agent-remediation-" + traceId + ".txt", "text/plain", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, INVALID_DOC_TYPE_PAYLOAD, traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);
        assertNotNull(taskId);

        String triggerReason = jdbcTemplate.queryForObject(
                "SELECT trigger_reason FROM agent_run WHERE task_id = ? ORDER BY id DESC LIMIT 1",
                String.class, taskId);
        assertEquals("EXCEPTION", triggerReason);

        Long runId = jdbcTemplate.queryForObject(
                "SELECT id FROM agent_run WHERE task_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, taskId);
        Integer agentStepCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_step WHERE run_id = ?", Integer.class, runId);
        assertNotNull(agentStepCount);
        assertTrue(agentStepCount > 0, "agent_step should not be empty for EXCEPTION run");

        String validateSnapshotKey = jdbcTemplate.queryForObject(
                "SELECT snapshot_key FROM task_step WHERE task_id = ? AND step_name = 'VALIDATE' "
                        + "ORDER BY id DESC LIMIT 1",
                String.class, taskId);
        assertNotNull(validateSnapshotKey);
        assertTrue(!validateSnapshotKey.isBlank(), "VALIDATE snapshot_key should not be blank");

        assertEquals("MANUAL_REVIEW", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
    }
}
