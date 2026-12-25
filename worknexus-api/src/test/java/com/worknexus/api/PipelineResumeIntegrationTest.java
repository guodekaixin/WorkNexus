package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.common.TraceContext;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.pipeline.ValidateResult;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.domain.state.TaskStatus;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.CheckpointRepository;
import com.worknexus.pipeline.ParseStage;
import com.worknexus.pipeline.PipelineCheckpoint;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.ValidateStage;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class PipelineResumeIntegrationTest {

    private static final long WORKSPACE_ID = 977001L;
    private static final List<String> ALL_STEPS =
            List.of("PARSE", "RECONSTRUCT", "VALIDATE", "CLASSIFY", "ARCHIVE");
    private static final String PAYLOAD = "{\"doc_type\":\"周报表\",\"amount\":100}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ImportService importService;

    @Autowired
    private PipelineOrchestrator pipelineOrchestrator;

    @Autowired
    private ParseStage parseStage;

    @Autowired
    private ValidateStage validateStage;

    @Autowired
    private CheckpointRepository checkpointRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private long operatorId;
    private long notificationUserId;
    private final List<Long> taskIds = new ArrayList<>();
    private final List<Long> dataRecordIds = new ArrayList<>();
    private final List<Long> documentIds = new ArrayList<>();
    private final List<String> traceIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        CurrentUser.clear();
        TraceContext.clear();
        operatorId = 870_000_000L + (long) (Math.random() * 100_000_000L);
        notificationUserId = 880_000_000L + (long) (Math.random() * 100_000_000L);
        taskIds.clear();
        dataRecordIds.clear();
        documentIds.clear();
        traceIds.clear();
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        TraceContext.clear();
        cleanupOwnRows();
    }

    @Test
    void shouldWriteFiveStepCheckpointAndRejectResumeWhenDone() throws Exception {
        String traceId = traceId();
        ImportResult imported = importDocument(traceId);
        Long taskId = pipelineOrchestrator.runFullPipeline(imported.getDataRecordId(), traceId);
        taskIds.add(taskId);

        PipelineCheckpoint checkpoint = checkpointRepository.load(taskId);
        assertNotNull(checkpoint);
        assertEquals(ALL_STEPS, checkpoint.completedSteps());
        assertEquals(imported.getDataRecordId(), checkpoint.dataRecordId());

        MvcResult resumed = mockMvc.perform(post("/api/pipeline/tasks/" + taskId + "/resume"))
                .andReturn();
        assertEquals(409, resumed.getResponse().getStatus());
        assertEquals("40902", json(resumed).get("code"));
        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        assertEquals(5, count("SELECT COUNT(*) FROM task_step WHERE task_id = ?", taskId));
        assertEquals(1, count(
                "SELECT COUNT(*) FROM archive_record WHERE data_record_id = ?",
                imported.getDataRecordId()));
    }

    @Test
    void shouldResumeFromClassifyingWithoutRepeatingReconstructEventOrArchive() throws Exception {
        String traceId = traceId();
        ImportResult imported = importDocument(traceId);
        Long documentId = imported.getDocumentId();
        Long dataRecordId = imported.getDataRecordId();
        Long taskId = insertProcessTask(documentId, dataRecordId, TaskStatus.CLASSIFYING, traceId);
        insertTaskStep(taskId, "PARSE");
        insertTaskStep(taskId, "RECONSTRUCT");
        insertTaskStep(taskId, "VALIDATE");

        ParsedDoc parsed = parseStage.parse(dataRecordId);
        ValidateResult validateResult = validateStage.validate(parsed, PAYLOAD);
        assertTrue(validateResult.isValid());
        PipelineCheckpoint checkpoint = PipelineCheckpoint.empty(dataRecordId, traceId)
                .withParsed(parsed)
                .withStep("PARSE")
                .withReconstructed(PAYLOAD)
                .withStep("RECONSTRUCT")
                .withValidate(validateResult, 0)
                .withStep("VALIDATE");
        checkpointRepository.save(taskId, checkpoint);

        // 模拟中断前已通知过重构完成：续跑不应再发布 ReconstructFinishedEvent
        jdbcTemplate.update(
                "INSERT INTO notification (user_id, type, title, payload, read_flag, created_at) "
                        + "VALUES (?, 'PIPELINE_RECONSTRUCTED', ?, ?, 0, NOW())",
                notificationUserId,
                "文档重构完成：任务 " + taskId,
                "{\"taskId\":" + taskId + ",\"documentId\":" + documentId + ",\"postId\":null}");

        MvcResult resumed;
        CurrentUser.set(notificationUserId);
        try {
            resumed = mockMvc.perform(post("/api/pipeline/tasks/" + taskId + "/resume")).andReturn();
        } finally {
            CurrentUser.clear();
        }
        assertEquals(200, resumed.getResponse().getStatus(), resumed.getResponse().getContentAsString());
        Map<String, Object> body = json(resumed);
        assertEquals(taskId, ((Number) body.get("taskId")).longValue());
        assertEquals("DONE", body.get("status"));
        assertEquals(ALL_STEPS, body.get("completedSteps"));

        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        for (String step : List.of("PARSE", "RECONSTRUCT", "VALIDATE")) {
            assertEquals(1, count(
                    "SELECT COUNT(*) FROM task_step WHERE task_id = ? AND step_name = ?",
                    taskId, step), "已有步骤不应重复执行: " + step);
        }
        assertEquals(1, count(
                "SELECT COUNT(*) FROM task_step WHERE task_id = ? AND step_name = 'CLASSIFY'",
                taskId));
        assertEquals(1, count(
                "SELECT COUNT(*) FROM task_step WHERE task_id = ? AND step_name = 'ARCHIVE'",
                taskId));
        assertEquals(5, count("SELECT COUNT(*) FROM task_step WHERE task_id = ?", taskId));

        assertEquals(1, count(
                "SELECT COUNT(*) FROM archive_record WHERE data_record_id = ?", dataRecordId));
        assertEquals(0, totalAgentRuns(taskId));

        assertEquals(1, count(
                "SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 'PIPELINE_RECONSTRUCTED'",
                notificationUserId));
        assertEquals(1, count(
                "SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 'DOC_CLASSIFIED'",
                notificationUserId));

        MvcResult checkpointResult = mockMvc.perform(
                get("/api/pipeline/tasks/" + taskId + "/checkpoint")).andReturn();
        assertEquals(200, checkpointResult.getResponse().getStatus());
        Map<String, Object> checkpointBody = json(checkpointResult);
        assertEquals("DONE", checkpointBody.get("status"));
        assertEquals(ALL_STEPS, checkpointBody.get("completedSteps"));
        assertEquals(List.of(), checkpointBody.get("pendingSteps"));
    }

    @Test
    void shouldResumeLegacyTaskWithoutCheckpointFromParse() throws Exception {
        String traceId = traceId();
        ImportResult imported = importDocument(traceId);
        Long taskId = insertProcessTask(
                imported.getDocumentId(), imported.getDataRecordId(), TaskStatus.PENDING, traceId);
        assertEquals(0, count(
                "SELECT COUNT(*) FROM pipeline_checkpoint WHERE task_id = ?", taskId));

        MvcResult resumed = mockMvc.perform(post("/api/pipeline/tasks/" + taskId + "/resume"))
                .andReturn();
        assertEquals(200, resumed.getResponse().getStatus(), resumed.getResponse().getContentAsString());
        Map<String, Object> body = json(resumed);
        assertEquals("DONE", body.get("status"));
        assertEquals(ALL_STEPS, body.get("completedSteps"));

        assertEquals("DONE", jdbcTemplate.queryForObject(
                "SELECT status FROM process_task WHERE id = ?", String.class, taskId));
        List<String> steps = jdbcTemplate.queryForList(
                "SELECT step_name FROM task_step WHERE task_id = ? ORDER BY id",
                String.class, taskId);
        assertEquals(ALL_STEPS, steps);
        assertEquals(1, count(
                "SELECT COUNT(*) FROM archive_record WHERE data_record_id = ?",
                imported.getDataRecordId()));

        MvcResult listResult = mockMvc.perform(
                get("/api/pipeline/tasks").param("limit", "50")).andReturn();
        assertEquals(200, listResult.getResponse().getStatus());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items =
                (List<Map<String, Object>>) json(listResult).get("items");
        Map<String, Object> ours = items.stream()
                .filter(item -> ((Number) item.get("taskId")).longValue() == taskId)
                .findFirst().orElseThrow();
        assertEquals("DONE", ours.get("status"));
        assertEquals(traceId, ours.get("traceId"));
        assertEquals(ALL_STEPS, ours.get("completedSteps"));
        assertNotNull(ours.get("dataRecordId"));
        assertNotNull(ours.get("documentId"));
        assertNotNull(ours.get("startedAt"));
        assertNotNull(ours.get("finishedAt"));
    }

    @Test
    void shouldReturn404WhenResumingMissingTask() throws Exception {
        long missingTaskId = 999_999_999L;
        MvcResult resumed = mockMvc.perform(
                post("/api/pipeline/tasks/" + missingTaskId + "/resume")).andReturn();
        assertEquals(404, resumed.getResponse().getStatus());
        assertEquals("40403", json(resumed).get("code"));

        MvcResult checkpoint = mockMvc.perform(
                get("/api/pipeline/tasks/" + missingTaskId + "/checkpoint")).andReturn();
        assertEquals(404, checkpoint.getResponse().getStatus());
        assertEquals("40403", json(checkpoint).get("code"));
    }

    private String traceId() {
        String traceId = UUID.randomUUID().toString();
        traceIds.add(traceId);
        return traceId;
    }

    private ImportResult importDocument(String traceId) {
        String fileName = "resume-" + UUID.randomUUID() + ".docx";
        ImportRequest req = new ImportRequest(
                WORKSPACE_ID, operatorId, fileName, "application/pdf", 2048L,
                SourceType.UPLOAD_DOC, PipelineCode.FULL_PIPELINE, PAYLOAD, traceId);
        ImportResult result = importService.importDocument(req);
        documentIds.add(result.getDocumentId());
        dataRecordIds.add(result.getDataRecordId());
        return result;
    }

    private Long insertProcessTask(
            Long documentId, Long dataRecordId, TaskStatus status, String traceId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO process_task (document_id, data_record_id, pipeline_code, status, "
                            + "trace_id, started_at) VALUES (?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, documentId);
            ps.setObject(2, dataRecordId);
            ps.setString(3, PipelineCode.FULL_PIPELINE.name());
            ps.setString(4, status.name());
            ps.setString(5, traceId);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert process_task did not return a generated key");
        }
        Long taskId = key.longValue();
        taskIds.add(taskId);
        return taskId;
    }

    private void insertTaskStep(Long taskId, String stepName) {
        jdbcTemplate.update(
                "INSERT INTO task_step (task_id, step_name, status, duration_ms, created_at) "
                        + "VALUES (?, ?, 'SUCCESS', 1, NOW())",
                taskId, stepName);
    }

    private int totalAgentRuns(Long taskId) {
        return count("SELECT COUNT(*) FROM agent_run WHERE task_id = ?", taskId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Map<String, Object> json(MvcResult result) throws Exception {
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readValue(content, Map.class);
    }

    private void cleanupOwnRows() {
        for (Long taskId : taskIds) {
            jdbcTemplate.update(
                    "DELETE FROM agent_step WHERE run_id IN "
                            + "(SELECT id FROM agent_run WHERE task_id = ?)", taskId);
            jdbcTemplate.update("DELETE FROM agent_run WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_step WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM pipeline_checkpoint WHERE task_id = ?", taskId);
            List<Long> conversationIds = jdbcTemplate.queryForList(
                    "SELECT id FROM conversation WHERE type = 'TASK' AND ref_id = ?",
                    Long.class, taskId);
            for (Long conversationId : conversationIds) {
                jdbcTemplate.update(
                        "DELETE FROM message WHERE conversation_id = ?", conversationId);
                jdbcTemplate.update(
                        "DELETE FROM conversation_member WHERE conversation_id = ?", conversationId);
                jdbcTemplate.update("DELETE FROM conversation WHERE id = ?", conversationId);
            }
            jdbcTemplate.update("DELETE FROM process_task WHERE id = ?", taskId);
        }
        for (Long dataRecordId : dataRecordIds) {
            jdbcTemplate.update(
                    "DELETE FROM archive_record WHERE data_record_id = ?", dataRecordId);
            jdbcTemplate.update(
                    "DELETE FROM review_queue WHERE data_record_id = ?", dataRecordId);
            jdbcTemplate.update("DELETE FROM data_record WHERE id = ?", dataRecordId);
        }
        for (Long documentId : documentIds) {
            jdbcTemplate.update("DELETE FROM document WHERE id = ?", documentId);
        }
        jdbcTemplate.update("DELETE FROM file_asset WHERE uploader_id = ?", operatorId);
        jdbcTemplate.update("DELETE FROM import_operation WHERE operator_id = ?", operatorId);
        jdbcTemplate.update("DELETE FROM notification WHERE user_id = ?", notificationUserId);
        for (String traceId : traceIds) {
            jdbcTemplate.update("DELETE FROM audit_log WHERE trace_id = ?", traceId);
        }
    }
}
