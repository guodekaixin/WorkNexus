package com.worknexus.api.chat;

import com.worknexus.pipeline.chat.ConversationPushHub;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

/**
 * 通知 WebSocket 处理器：客户端发送 {"action":"subscribe","topic":"/topic/conversation/{id}"}
 * 订阅会话消息，{"action":"unsubscribe","topic":...} 取消订阅。v1 演示口径不强制认证。
 */
@Component
public class NotifyWebSocketHandler extends TextWebSocketHandler {

    private final ConversationPushHub pushHub;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<String, Consumer<String>>> subscriptions =
            new ConcurrentHashMap<>();

    public NotifyWebSocketHandler(ConversationPushHub pushHub) {
        this.pushHub = pushHub;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.put(session.getId(), session);
        subscriptions.put(session.getId(), new ConcurrentHashMap<>());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        WsCommand command;
        try {
            command = objectMapper.readValue(message.getPayload(), WsCommand.class);
        } catch (RuntimeException ex) {
            return;
        }
        if (command == null || command.action() == null || command.topic() == null) {
            return;
        }
        Long conversationId = parseConversationId(command.topic());
        if (conversationId == null) {
            return;
        }
        String topic = ConversationPushHub.topicFor(conversationId);
        Map<String, Consumer<String>> sessionTopics =
                subscriptions.computeIfAbsent(session.getId(), key -> new ConcurrentHashMap<>());
        if ("subscribe".equals(command.action())) {
            Consumer<String> listener = json -> sendText(session, json);
            Consumer<String> previous = sessionTopics.put(topic, listener);
            if (previous != null) {
                pushHub.unsubscribe(topic, previous);
            }
            pushHub.subscribe(topic, listener);
        } else if ("unsubscribe".equals(command.action())) {
            Consumer<String> listener = sessionTopics.remove(topic);
            if (listener != null) {
                pushHub.unsubscribe(topic, listener);
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        cleanup(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        cleanup(session.getId());
    }

    private void cleanup(String sessionId) {
        sessions.remove(sessionId);
        Map<String, Consumer<String>> sessionTopics = subscriptions.remove(sessionId);
        if (sessionTopics == null) {
            return;
        }
        for (Map.Entry<String, Consumer<String>> entry : sessionTopics.entrySet()) {
            pushHub.unsubscribe(entry.getKey(), entry.getValue());
        }
    }

    private void sendText(WebSocketSession session, String text) {
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(text));
                }
            }
        } catch (IOException ex) {
            // 发送失败时会话即将关闭，由 afterConnectionClosed 统一清理订阅
        }
    }

    private static Long parseConversationId(String topic) {
        if (!topic.startsWith(ConversationPushHub.TOPIC_PREFIX)) {
            return null;
        }
        String raw = topic.substring(ConversationPushHub.TOPIC_PREFIX.length());
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public record WsCommand(String action, String topic) {
    }
}
