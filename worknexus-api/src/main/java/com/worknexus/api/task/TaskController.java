package com.worknexus.api.task;

import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.pipeline.chat.ConversationService;
import com.worknexus.pipeline.chat.SystemMessageService;
import com.worknexus.pipeline.task.TaskService;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务书 REST 入口：模板、任务书、分发、回执、进度、汇总与周报。
 */
@RestController
@RequestMapping("/api/tasks")
@Import({
        TaskService.class,
        SystemMessageService.class,
        ConversationService.class,
        FileAssetService.class,
        StorageConfig.class
})
public class TaskController {

    private static final MediaType TEXT_MARKDOWN =
            MediaType.parseMediaType("text/markdown;charset=UTF-8");

    private final TaskService taskService;

    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    @PostMapping("/task-templates")
    public Map<String, Object> createTemplate(@RequestBody CreateTemplateRequest request) {
        Long id = taskService.createTemplate(
                request.name(), request.itemsJson(), request.deptId(), request.createdBy());
        return Map.of("id", id);
    }

    @PostMapping("/task-books")
    public Map<String, Object> createBook(@RequestBody CreateBookRequest request) {
        Long bookId = taskService.createBook(
                request.templateId(), request.title(), request.periodStart(),
                request.periodEnd(), request.deptId(), request.creatorId());
        return Map.of("bookId", bookId);
    }

    @PostMapping("/task-books/{id}/publish")
    public TaskService.PublishResult publishBook(
            @PathVariable Long id, @RequestBody PublishRequest request) {
        return taskService.publishBook(id, request.mode(), request.targetIds());
    }

    @PostMapping("/assignments/{id}/receipt")
    public Map<String, Object> submitReceipt(
            @PathVariable Long id, @RequestBody ReceiptRequest request) {
        Long receiptId = taskService.submitReceipt(
                id, request.submitterId(), request.content(), request.attachmentsJson());
        return Map.of("receiptId", receiptId);
    }

    @PutMapping("/assignments/{id}/progress")
    public Map<String, Object> updateProgress(
            @PathVariable Long id, @RequestBody ProgressRequest request) {
        taskService.updateProgress(id, request.status(), request.progress());
        return Map.of("assignmentId", id, "status", request.status(), "progress", request.progress());
    }

    @GetMapping("/task-books/{id}/summary")
    public Map<String, Object> summary(@PathVariable Long id) {
        return taskService.summary(id);
    }

    @GetMapping(value = "/task-books/{id}/weekly-report", produces = "text/markdown")
    public ResponseEntity<String> weeklyReport(@PathVariable Long id) {
        return ResponseEntity.ok()
                .contentType(TEXT_MARKDOWN)
                .body(taskService.weeklyReport(id));
    }

    public record CreateTemplateRequest(
            String name, String itemsJson, Long deptId, Long createdBy) {
    }

    public record CreateBookRequest(
            Long templateId, String title, String periodStart, String periodEnd,
            Long deptId, Long creatorId) {
    }

    public record PublishRequest(String mode, List<Long> targetIds) {
    }

    public record ReceiptRequest(Long submitterId, String content, String attachmentsJson) {
    }

    public record ProgressRequest(String status, Integer progress) {
    }
}
