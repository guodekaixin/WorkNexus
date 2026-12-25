package com.worknexus.api.forum;

import com.worknexus.api.auth.AuthException;
import com.worknexus.api.auth.CurrentUser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 社交论坛 REST 入口：仅要求已登录，可见性由服务层统一判定。
 */
@RestController
@RequestMapping("/api/forum")
public class ForumController {

    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_SIZE = 20;

    private final ForumService forumService;

    public ForumController(ForumService forumService) {
        this.forumService = forumService;
    }

    @GetMapping("/topics")
    public List<ForumService.TopicItem> topics() {
        return forumService.topics(requireUserId());
    }

    @GetMapping("/posts")
    public ForumService.PostPage listPosts(
            @RequestParam(value = "topicId", required = false) Long topicId,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "page", required = false) String page,
            @RequestParam(value = "size", required = false) String size) {
        Long viewerId = requireUserId();
        int safePage = parseIntOrDefault(page, DEFAULT_PAGE);
        int safeSize = parseIntOrDefault(size, DEFAULT_SIZE);
        return forumService.listPosts(viewerId, topicId, q, safePage, safeSize);
    }

    @PostMapping("/posts")
    public ResponseEntity<ForumService.PostDetail> createPost(
            @RequestBody ForumService.CreatePostRequest request) {
        ForumService.PostDetail detail = forumService.createPost(requireUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(detail);
    }

    @GetMapping("/posts/{id}")
    public ForumService.PostDetail detail(@PathVariable("id") Long postId) {
        return forumService.detail(requireUserId(), postId);
    }

    @PostMapping("/posts/{id}/comments")
    public ResponseEntity<ForumService.CreatedComment> createComment(
            @PathVariable("id") Long postId,
            @RequestBody(required = false) CommentRequest request) {
        String content = request == null ? null : request.content();
        ForumService.CreatedComment comment =
                forumService.createComment(requireUserId(), postId, content);
        return ResponseEntity.status(HttpStatus.CREATED).body(comment);
    }

    @PostMapping("/posts/{id}/like")
    public ForumService.LikeResult like(@PathVariable("id") Long postId) {
        return forumService.like(requireUserId(), postId);
    }

    @DeleteMapping("/posts/{id}/like")
    public ForumService.LikeResult unlike(@PathVariable("id") Long postId) {
        return forumService.unlike(requireUserId(), postId);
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

    @ExceptionHandler(ForumNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(ForumNotFoundException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "40402");
        body.put("message", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }

    public record CommentRequest(String content) {
    }
}
