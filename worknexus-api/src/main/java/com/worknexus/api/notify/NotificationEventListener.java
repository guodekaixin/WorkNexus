package com.worknexus.api.notify;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.domain.event.ClassifiedEvent;
import com.worknexus.domain.event.ReconstructFinishedEvent;
import com.worknexus.domain.event.ReviewCorrectedEvent;
import com.worknexus.domain.event.TaskOverdueEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 领域事件监听：以当前请求用户为接收人写入通知；无当前用户时跳过，异常吞掉只记 warn 日志。
 */
@Component
public class NotificationEventListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationEventListener.class);
    private static final int TITLE_MAX_LENGTH = 256;

    private final NotificationService notificationService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NotificationEventListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @EventListener
    public void onReconstructFinished(ReconstructFinishedEvent event) {
        try {
            Long userId = CurrentUser.get();
            if (userId == null) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("taskId", event.getTaskId());
            payload.put("documentId", event.getDocumentId());
            payload.put("postId", null);
            notificationService.insert(
                    userId,
                    "PIPELINE_RECONSTRUCTED",
                    truncate("文档重构完成：任务 " + event.getTaskId()),
                    objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            log.warn("failed to write notification for ReconstructFinishedEvent", ex);
        }
    }

    @EventListener
    public void onClassified(ClassifiedEvent event) {
        try {
            Long userId = CurrentUser.get();
            if (userId == null) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("taskId", event.getTaskId());
            payload.put("documentId", event.getDocumentId());
            payload.put("categoryId", event.getCategoryId());
            payload.put("basisType", event.getBasisType());
            notificationService.insert(
                    userId,
                    "DOC_CLASSIFIED",
                    truncate("文档分类完成：分类 " + event.getCategoryId()),
                    objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            log.warn("failed to write notification for ClassifiedEvent", ex);
        }
    }

    @EventListener
    public void onReviewCorrected(ReviewCorrectedEvent event) {
        try {
            Long userId = CurrentUser.get();
            if (userId == null) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reviewId", event.getReviewId());
            payload.put("documentId", event.getDocumentId());
            payload.put("correctedCategoryId", event.getCorrectedCategoryId());
            notificationService.insert(
                    userId,
                    "REVIEW_CORRECTED",
                    truncate("复核已改判：复核单 " + event.getReviewId()),
                    objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            log.warn("failed to write notification for ReviewCorrectedEvent", ex);
        }
    }

    @EventListener
    public void onTaskOverdue(TaskOverdueEvent event) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("assignmentId", event.getAssignmentId());
            payload.put("dueAt", event.getDueAt() == null ? null : event.getDueAt().toString());
            payload.put("postId", null);
            notificationService.insert(
                    event.getAssigneeId(),
                    "TASK_OVERDUE",
                    truncate("任务已逾期：" + event.getTitle()),
                    objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            log.warn("failed to write notification for TaskOverdueEvent", ex);
        }
    }

    private static String truncate(String title) {
        if (title == null || title.length() <= TITLE_MAX_LENGTH) {
            return title;
        }
        return title.substring(0, TITLE_MAX_LENGTH);
    }
}
