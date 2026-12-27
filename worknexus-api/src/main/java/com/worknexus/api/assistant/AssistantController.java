package com.worknexus.api.assistant;

import com.worknexus.api.auth.AuthException;
import com.worknexus.api.auth.CurrentUser;
import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.imports.DocumentImportedRecorder;
import com.worknexus.infra.imports.ImportRepository;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.infra.ocr.OcrConfig;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.infra.vector.VectorConfig;
import com.worknexus.pipeline.ArchiveStage;
import com.worknexus.pipeline.AuditService;
import com.worknexus.pipeline.CheckpointRepository;
import com.worknexus.pipeline.ClassifyStage;
import com.worknexus.pipeline.CoverageCalculator;
import com.worknexus.pipeline.FormatValidator;
import com.worknexus.pipeline.ParseStage;
import com.worknexus.pipeline.PipelineOrchestrator;
import com.worknexus.pipeline.ProgressHub;
import com.worknexus.pipeline.ReconstructStage;
import com.worknexus.pipeline.ReviewService;
import com.worknexus.pipeline.SnapshotService;
import com.worknexus.pipeline.ValidateStage;
import com.worknexus.pipeline.agent.AgentRuntime;
import com.worknexus.pipeline.agent.AgentTraceRepository;
import com.worknexus.pipeline.agent.ModelGatewayConfig;
import com.worknexus.pipeline.agent.ToolRegistry;
import com.worknexus.pipeline.chat.ConversationPushHub;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.chat.SystemMessageService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能体助手 REST 入口：会话、资料检索提问、提交处理、结果确认与轨迹查询。
 */
@RestController
@RequestMapping("/api/assistant")
@Import({
        PipelineOrchestrator.class,
        SystemMessageService.class,
        ConversationService.class,
        ConversationPushHub.class,
        FileAssetService.class,
        ProgressHub.class,
        ParseStage.class,
        ReconstructStage.class,
        ValidateStage.class,
        ClassifyStage.class,
        ArchiveStage.class,
        SnapshotService.class,
        CheckpointRepository.class,
        StorageConfig.class,
        OcrConfig.class,
        VectorConfig.class,
        ReviewService.class,
        ImportService.class,
        ImportRepository.class,
        DocumentImportedRecorder.class,
        ToolRegistry.class,
        CoverageCalculator.class,
        FormatValidator.class,
        ModelGatewayConfig.class,
        AgentRuntime.class,
        AgentTraceRepository.class,
        AuditService.class
})
public class AssistantController {

    private final AssistantService assistantService;

    public AssistantController(AssistantService assistantService) {
        this.assistantService = assistantService;
    }

    @PostMapping("/sessions")
    public ResponseEntity<AssistantService.CreatedSession> createSession(
            @RequestBody(required = false) AssistantService.CreateSessionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(assistantService.createSession(requireUserId(), request));
    }

    @GetMapping("/sessions")
    public List<AssistantService.SessionSummary> listSessions() {
        return assistantService.listSessions(requireUserId());
    }

    @GetMapping("/sessions/{id}")
    public AssistantService.SessionDetail getSession(@PathVariable("id") Long sessionId) {
        return assistantService.getSession(requireUserId(), sessionId);
    }

    @PostMapping("/sessions/{id}/messages")
    public AssistantService.AskResponse ask(
            @PathVariable("id") Long sessionId,
            @RequestBody(required = false) AssistantService.AskRequest request) {
        String content = request == null ? null : request.content();
        return assistantService.ask(requireUserId(), sessionId, content);
    }

    @PostMapping("/rag/ask")
    public AssistantService.RagResponse ragAsk(
            @RequestBody(required = false) RagRequest request) {
        return assistantService.ragAsk(
                requireUserId(), request == null ? null : request.question());
    }

    public record RagRequest(String question) {
    }

    @PostMapping("/sessions/{id}/submit")
    public ResponseEntity<Map<String, Object>> submit(
            @PathVariable("id") Long sessionId,
            @RequestBody(required = false) AssistantService.SubmitRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(assistantService.submit(requireUserId(), sessionId, request));
    }

    @PostMapping("/results/{id}/accept")
    public AssistantService.AcceptResult accept(@PathVariable("id") Long resultId) {
        return assistantService.accept(requireUserId(), resultId);
    }

    @PostMapping("/results/{id}/revise")
    public AssistantService.ReviseResult revise(
            @PathVariable("id") Long resultId,
            @RequestBody(required = false) AssistantService.ReviseRequest request) {
        return assistantService.revise(requireUserId(), resultId, request);
    }

    @PostMapping("/results/{id}/reject")
    public AssistantService.RejectResult reject(
            @PathVariable("id") Long resultId,
            @RequestBody(required = false) AssistantService.RejectRequest request) {
        String reason = request == null ? null : request.reason();
        return assistantService.reject(requireUserId(), resultId, reason);
    }

    @GetMapping("/results/pending")
    public List<AssistantService.ResultItem> listPendingResults() {
        return assistantService.listPendingResults(requireUserId());
    }

    @GetMapping("/results/{id}")
    public Map<String, Object> getResult(@PathVariable("id") Long resultId) {
        return assistantService.getResultDetail(requireUserId(), resultId);
    }

    @GetMapping("/results/{id}/steps")
    public AssistantService.ResultSteps getResultSteps(@PathVariable("id") Long resultId) {
        return assistantService.getResultSteps(requireUserId(), resultId);
    }

    @GetMapping("/categories")
    public List<AssistantService.CategoryItem> listCategories() {
        requireUserId();
        return assistantService.listCategories();
    }

    @GetMapping("/tools")
    public AssistantService.ToolList listTools() {
        requireUserId();
        return assistantService.listTools();
    }

    private Long requireUserId() {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw AuthException.unauthenticated();
        }
        return userId;
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<?> handleAuthException(AuthException ex) {
        return ResponseEntity.status(ex.getHttpStatus()).body(ex.toBody());
    }

    @ExceptionHandler(AssistantException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(AssistantException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "40403");
        body.put("message", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }

    @ExceptionHandler(AssistantConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(AssistantConflictException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "40902");
        body.put("message", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }
}
