package com.worknexus.api.notify;

import com.worknexus.api.auth.AuthException;
import com.worknexus.api.auth.CurrentUser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知中心 REST 入口：所有接口仅要求已登录，只能读写当前用户自己的通知。
 */
@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_SIZE = 20;

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    public NotificationListResponse list(
            @RequestParam(value = "unreadOnly", defaultValue = "false") boolean unreadOnly,
            @RequestParam(value = "page", required = false) String page,
            @RequestParam(value = "size", required = false) String size) {
        Long userId = requireUserId();
        int safePage = parseIntOrDefault(page, DEFAULT_PAGE);
        int safeSize = parseIntOrDefault(size, DEFAULT_SIZE);
        List<NotificationService.NotificationItem> items =
                notificationService.list(userId, unreadOnly, safePage, safeSize);
        long unreadCount = notificationService.unreadCount(userId);
        long total = notificationService.total(userId, unreadOnly);
        return new NotificationListResponse(items, unreadCount, total);
    }

    @GetMapping("/unread-count")
    public UnreadCountResponse unreadCount() {
        Long userId = requireUserId();
        return new UnreadCountResponse(notificationService.unreadCount(userId));
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<?> markRead(@PathVariable("id") Long notificationId) {
        Long userId = requireUserId();
        if (!notificationService.markRead(userId, notificationId)) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", "40401");
            body.put("message", "通知不存在");
            return ResponseEntity.status(404).body(body);
        }
        return ResponseEntity.ok(new ReadResponse(
                notificationId, true, notificationService.unreadCount(userId)));
    }

    @PostMapping("/read-all")
    public ReadAllResponse markAllRead() {
        Long userId = requireUserId();
        int updated = notificationService.markAllRead(userId);
        return new ReadAllResponse(updated, 0L);
    }

    private Long requireUserId() {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw AuthException.unauthenticated();
        }
        return userId;
    }

    private static int parseIntOrDefault(String value, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<?> handleAuthException(AuthException ex) {
        return ResponseEntity.status(ex.getHttpStatus()).body(ex.toBody());
    }

    public record NotificationListResponse(
            List<NotificationService.NotificationItem> items,
            long unreadCount,
            long total) {
    }

    public record UnreadCountResponse(long unreadCount) {
    }

    public record ReadResponse(Long id, boolean read, long unreadCount) {
    }

    public record ReadAllResponse(int updated, long unreadCount) {
    }
}
