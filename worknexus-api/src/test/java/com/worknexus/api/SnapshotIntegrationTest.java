package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.task.SnapshotController;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.infra.storage.StorageService;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.SnapshotService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class SnapshotIntegrationTest {

    private static final long WORKSPACE_ID = 99003L;
    private static final List<String> SUCCESS_STEPS =
            List.of("PARSE", "RECONSTRUCT", "VALIDATE", "CLASSIFY", "ARCHIVE");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @Autowired
    private SnapshotService snapshotService;

    @Autowired
    private SnapshotController snapshotController;

    @Autowired
    private StorageService storageService;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM agent_step");
        jdbcTemplate.update("DELETE FROM agent_run");
        jdbcTemplate.update("DELETE FROM task_step");
        jdbcTemplate.update("DELETE FROM review_queue");
        jdbcTemplate.update("DELETE FROM archive_record");
        jdbcTemplate.update("DELETE FROM process_task");
        jdbcTemplate.update("DELETE FROM data_record");
        jdbcTemplate.update("DELETE FROM document");
        jdbcTemplate.update("DELETE FROM file_asset");
        jdbcTemplate.update("DELETE FROM import_operation");
        jdbcTemplate.update("DELETE FROM audit_log");
    }

    @Test
    void shouldWriteImmutableSnapshotForEverySuccessStepAndReadItBack() {
        String traceId = "trace-snap-1";
        ImportRequest req = new ImportRequest(
                WORKSPACE_ID, 99103L, "snapshot.docx", "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE,
                "{\"doc_type\":\"周报表\",\"title\":\"Snapshot Doc\",\"amount\":42}", traceId);
        ImportResult imported = importService.importDocument(req);
        assertNotNull(imported.getDataRecordId());

        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);
        assertNotNull(taskId);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT step_name, snapshot_key FROM task_step WHERE task_id = ? ORDER BY id",
                taskId);
        assertEquals(5, rows.size());

        String prefix = "snapshots/" + taskId + "/";
        for (String step : SUCCESS_STEPS) {
            String key = jdbcTemplate.queryForObject(
                    "SELECT snapshot_key FROM task_step WHERE task_id = ? AND step_name = ?",
                    String.class, taskId, step);
            assertNotNull(key, "snapshot_key missing for " + step);
            assertTrue(key.startsWith(prefix), "unexpected key for " + step + ": " + key);
            assertTrue(key.endsWith(".json"), "unexpected key suffix for " + step + ": " + key);
            assertTrue(storageService.exists(key), "snapshot object missing for " + step);

            String content = snapshotService.readSnapshot(taskId, step);
            assertTrue(content.contains(step), "snapshot content missing step name: " + content);
            assertTrue(content.contains("\"taskId\":" + taskId),
                    "snapshot content missing taskId: " + content);
        }

        Map<String, Object> response = snapshotController.get(taskId, "RECONSTRUCT");
        String reconstructKey = jdbcTemplate.queryForObject(
                "SELECT snapshot_key FROM task_step WHERE task_id = ? AND step_name = ?",
                String.class, taskId, "RECONSTRUCT");
        assertEquals(taskId, ((Number) response.get("taskId")).longValue());
        assertEquals("RECONSTRUCT", response.get("step"));
        assertEquals(reconstructKey, response.get("snapshotKey"));
        assertEquals(snapshotService.readSnapshot(taskId, "RECONSTRUCT"), response.get("content"));
    }

    @Test
    void shouldWriteFailureSnapshotAndPropagateMissingDataRecordException() {
        String key = snapshotService.writeFailureSnapshot(99999L, "RECONSTRUCT", "boom");
        assertNotNull(key);
        assertTrue(key.startsWith("snapshots/99999/RECONSTRUCT-"));
        assertTrue(key.endsWith(".json"));
        assertTrue(storageService.exists(key));

        String stored = new String(storageService.get(key), StandardCharsets.UTF_8);
        assertTrue(stored.contains("boom"), "failure snapshot missing error: " + stored);
        assertTrue(stored.contains("RECONSTRUCT"), "failure snapshot missing step: " + stored);

        int taskStepsBefore = count("task_step");
        assertThrows(RuntimeException.class,
                () -> pipelineOrchestrator.runFullPipeline(99999999L, "trace-snap-missing"));
        assertEquals(taskStepsBefore, count("task_step"));
    }

    @Test
    void shouldRejectReadingSnapshotForStepWithoutSnapshot() {
        IllegalArgumentException missing = assertThrows(
                IllegalArgumentException.class,
                () -> snapshotService.readSnapshot(99998L, "PARSE"));
        assertEquals("no snapshot for task 99998 step PARSE", missing.getMessage());
        assertNull(snapshotService.keyOf(99998L, "PARSE"));

        jdbcTemplate.update(
                "INSERT INTO task_step (task_id, step_name, status, duration_ms, created_at) "
                        + "VALUES (88888, 'PARSE', 'SUCCESS', 1, NOW())");
        IllegalArgumentException emptyKey = assertThrows(
                IllegalArgumentException.class,
                () -> snapshotService.readSnapshot(88888L, "PARSE"));
        assertEquals("no snapshot for task 88888 step PARSE", emptyKey.getMessage());
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
