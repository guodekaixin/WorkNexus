package com.worknexus.api.chat;

import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.pipeline.chat.ConversationPushHub;
import com.worknexus.pipeline.chat.ConversationService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话与消息 REST 入口：会话列表/创建、增量拉取消息、发送消息、推进已读游标。
 */
@RestController
@RequestMapping("/api/chat")
@Import({
        ConversationService.class,
        ConversationPushHub.class,
        FileAssetService.class,
        StorageConfig.class
})
public class ChatController {

    private static final Long DEMO_USER_ID = 1L;

    private final ConversationService conversationService;
    private final FileAssetService fileAssetService;

    public ChatController(
            ConversationService conversationService, FileAssetService fileAssetService) {
        this.conversationService = conversationService;
        this.fileAssetService = fileAssetService;
    }

    @GetMapping("/conversations")
    public List<ConversationService.ConversationSummary> listMine() {
        return conversationService.listMine(DEMO_USER_ID);
    }

    @PostMapping("/conversations")
    public Map<String, Object> createOrJoin(@RequestBody CreateConversationRequest request) {
        Long conversationId = conversationService.createOrJoin(
                request.type(), request.refId(), DEMO_USER_ID, request.title());
        return Map.of("conversationId", conversationId);
    }

    @GetMapping("/conversations/{id}/messages")
    public List<ConversationService.MessageItem> messagesAfter(
            @PathVariable Long id,
            @RequestParam(name = "after", required = false, defaultValue = "0") Long afterMsgId) {
        return conversationService.messagesAfter(id, DEMO_USER_ID, afterMsgId);
    }

    @PostMapping("/conversations/{id}/messages")
    public Map<String, Object> appendMessage(
            @PathVariable Long id, @RequestBody SendMessageRequest request) {
        Long senderId = request.senderId() == null ? DEMO_USER_ID : request.senderId();
        Long messageId = conversationService.appendMessage(
                id, senderId, request.content(), request.msgType(), request.fileAssetId());
        if ("FILE".equals(request.msgType())) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("messageId", messageId);
            result.put("fileAssetId", request.fileAssetId());
            result.put("fileUrl", fileAssetService.presignedUrl(request.fileAssetId(), 300));
            return result;
        }
        return Map.of("messageId", messageId);
    }

    @PutMapping("/conversations/{id}/read")
    public Map<String, Object> markRead(
            @PathVariable Long id, @RequestBody MarkReadRequest request) {
        conversationService.markRead(id, DEMO_USER_ID, request.msgId());
        return Map.of("status", "OK");
    }

    public record CreateConversationRequest(String type, Long refId, String title) {
    }

    public record SendMessageRequest(
            Long senderId, String content, String msgType, Long fileAssetId) {
    }

    public record MarkReadRequest(Long msgId) {
    }
}
