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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class AgentRuntimeIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @BeforeEach
    void cleanTables() {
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
    void shouldWriteAgentRunAndStepsDuringFullPipeline() {
        String traceId = UUID.randomUUID().toString();
        String payload = "{\"doc_type\":\"周报表\",\"amount\":100}";
        ImportRequest req = new ImportRequest(
                700L, 800L, "agent-trace.docx", "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, payload, traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);
        assertNotNull(taskId);

        assertEquals(1, countRows("agent_run", "task_id = ?", taskId));
        Long runId = jdbcTemplate.queryForObject(
                "SELECT id FROM agent_run WHERE task_id = ?", Long.class, taskId);
        assertNotNull(runId);
        assertEquals("RECONSTRUCT", jdbcTemplate.queryForObject(
                "SELECT trigger_reason FROM agent_run WHERE id = ?", String.class, runId));
        assertEquals("SUCCESS", jdbcTemplate.queryForObject(
                "SELECT status FROM agent_run WHERE id = ?", String.class, runId));
        assertEquals(8, jdbcTemplate.queryForObject(
                "SELECT max_steps FROM agent_run WHERE id = ?", Integer.class, runId));
        Integer usedSteps = jdbcTemplate.queryForObject(
                "SELECT used_steps FROM agent_run WHERE id = ?", Integer.class, runId);
        assertNotNull(usedSteps);
        assertTrue(usedSteps >= 1);
        String plan = jdbcTemplate.queryForObject(
                "SELECT plan FROM agent_run WHERE id = ?", String.class, runId);
        assertNotNull(plan);
        assertTrue(plan.contains("maxSteps"));

        List<Integer> seqs = jdbcTemplate.queryForList(
                "SELECT seq FROM agent_step WHERE run_id = ? ORDER BY seq ASC", Integer.class, runId);
        assertEquals(usedSteps.intValue(), seqs.size());
        List<Integer> expectedSeqs = new ArrayList<>();
        for (int i = 1; i <= usedSteps; i++) {
            expectedSeqs.add(i);
        }
        assertEquals(expectedSeqs, seqs);

        for (Integer seq : seqs) {
            List<String> thought = jdbcTemplate.queryForList(
                    "SELECT thought FROM agent_step WHERE run_id = ? AND seq = ?",
                    String.class, runId, seq);
            assertEquals(1, thought.size());
            assertNotNull(thought.get(0));
            String toolName = jdbcTemplate.queryForObject(
                    "SELECT tool_name FROM agent_step WHERE run_id = ? AND seq = ?",
                    String.class, runId, seq);
            assertNotNull(toolName);
            String digest = jdbcTemplate.queryForObject(
                    "SELECT tool_result_digest FROM agent_step WHERE run_id = ? AND seq = ?",
                    String.class, runId, seq);
            assertNotNull(digest);
        }

        assertEquals(5, countRows("task_step", "task_id = ?", taskId));
    }

    private int countRows(String table, String where, Object... args) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + where, Integer.class, args);
        return value == null ? 0 : value;
    }
}
