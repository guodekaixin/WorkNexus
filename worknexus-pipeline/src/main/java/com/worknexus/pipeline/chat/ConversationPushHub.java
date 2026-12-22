package com.worknexus.pipeline.chat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 会话消息推送中心：按 /topic/conversation/{id} 维护订阅回调，publish 时广播消息摘要。
 * 推送通道（WebSocket 会话）由 api 层注册回调，本类不依赖 WebSocket API。
 */
@Component
public class ConversationPushHub {

    public static final String TOPIC_PREFIX = "/topic/conversation/";

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<Consumer<String>>> subscribers =
            new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public static String topicFor(Long conversationId) {
        return TOPIC_PREFIX + conversationId;
    }

    public void subscribe(String destination, Consumer<String> listener) {
        if (destination == null || listener == null) {
            throw new IllegalArgumentException("destination and listener must not be null");
        }
        subscribers.computeIfAbsent(destination, key -> new CopyOnWriteArrayList<>()).add(listener);
    }

    public void unsubscribe(String destination, Consumer<String> listener) {
        List<Consumer<String>> listeners = subscribers.get(destination);
        if (listeners == null) {
            return;
        }
        listeners.remove(listener);
        if (listeners.isEmpty()) {
            subscribers.remove(destination, listeners);
        }
    }

    public void publish(Long conversationId, Map<String, Object> payload) {
        if (conversationId == null) {
            throw new IllegalArgumentException("conversationId must not be null");
        }
        String destination = topicFor(conversationId);
        List<Consumer<String>> listeners = subscribers.get(destination);
        if (listeners == null || listeners.isEmpty()) {
            return;
        }
        String json = objectMapper.writeValueAsString(payload);
        for (Consumer<String> listener : listeners) {
            try {
                listener.accept(json);
            } catch (RuntimeException ex) {
                unsubscribe(destination, listener);
            }
        }
    }

    public int subscriberCount(Long conversationId) {
        List<Consumer<String>> listeners = subscribers.get(topicFor(conversationId));
        return listeners == null ? 0 : listeners.size();
    }
}
