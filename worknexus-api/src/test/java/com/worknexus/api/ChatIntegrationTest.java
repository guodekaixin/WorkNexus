package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.chat.NotifyWebSocketHandler;
import com.worknexus.api.chat.WebSocketConfig;
import com.worknexus.pipeline.chat.ConversationPushHub;
import com.worknexus.pipeline.chat.ConversationService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;

@SpringBootTest
class ChatIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ConversationPushHub conversationPushHub;

    @Autowired
    private NotifyWebSocketHandler notifyWebSocketHandler;

    @Autowired
    private WebSocketConfig webSocketConfig;

    @Autowired
    private ApplicationContext applicationContext;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM message");
        jdbcTemplate.update("DELETE FROM conversation_member");
        jdbcTemplate.update("DELETE FROM conversation");
        jdbcTemplate.update("DELETE FROM notification");
    }

    @Test
    void shouldReuseConversationForSameTypeAndRefWithoutDuplicateMembers() {
        Long first = conversationService.createOrJoin("TASK", 9001L, 1L, "任务讨论");
        Long second = conversationService.createOrJoin("TASK", 9001L, 2L, "任务讨论");
        Long third = conversationService.createOrJoin("TASK", 9001L, 2L, "任务讨论");

        assertEquals(first, second);
        assertEquals(first, third);
        assertEquals(1, countAll("conversation"));
        assertEquals(2, countAll("conversation_member"));
        assertEquals("OWNER", jdbcTemplate.queryForObject(
                "SELECT role FROM conversation_member WHERE conversation_id = ? AND user_id = ?",
                String.class, first, 1L));
        assertEquals("MEMBER", jdbcTemplate.queryForObject(
                "SELECT role FROM conversation_member WHERE conversation_id = ? AND user_id = ?",
                String.class, first, 2L));

        Long otherType = conversationService.createOrJoin("DOC", 9001L, 1L, "文档讨论");
        assertTrue(!otherType.equals(first));
        assertEquals(2, countAll("conversation"));
    }

    @Test
    void shouldTrackUnreadAndAdvanceCursorByMessagesAfterAndMarkRead() {
        Long conversationId = conversationService.createOrJoin("TASK", 9002L, 1L, "未读测试");
        conversationService.createOrJoin("TASK", 9002L, 2L, "未读测试");

        assertEquals(0L, unreadCount(conversationId, 2L));

        Long firstId = conversationService.appendMessage(
                conversationId, 1L, "第一条", "TEXT", null);
        Long secondId = conversationService.appendMessage(
                conversationId, 1L, "第二条", "TEXT", null);

        assertEquals(2L, unreadCount(conversationId, 2L));

        List<ConversationService.MessageItem> delta =
                conversationService.messagesAfter(conversationId, 2L, 0L);
        assertEquals(2, delta.size());
        assertEquals(firstId, delta.get(0).id());
        assertEquals(secondId, delta.get(1).id());
        assertEquals("第一条", delta.get(0).content());
        assertEquals("第二条", delta.get(1).content());
        assertEquals(0L, unreadCount(conversationId, 2L));

        Long thirdId = conversationService.appendMessage(
                conversationId, 1L, "第三条", "TEXT", null);
        assertEquals(1L, unreadCount(conversationId, 2L));

        List<ConversationService.MessageItem> incremental =
                conversationService.messagesAfter(conversationId, 2L, secondId);
        assertEquals(1, incremental.size());
        assertEquals(thirdId, incremental.get(0).id());
        assertEquals(0L, unreadCount(conversationId, 2L));

        Long fourthId = conversationService.appendMessage(
                conversationId, 1L, "第四条", "TEXT", null);
        conversationService.markRead(conversationId, 2L, thirdId);
        assertEquals(1L, unreadCount(conversationId, 2L));
        conversationService.markRead(conversationId, 2L, fourthId);
        assertEquals(0L, unreadCount(conversationId, 2L));
        conversationService.markRead(conversationId, 2L, firstId);
        assertEquals(0L, unreadCount(conversationId, 2L));
    }

    @Test
    void shouldWriteSystemMessageAndRejectUnknownMessageType() {
        Long conversationId = conversationService.createOrJoin("REVIEW", 9003L, 1L, "系统消息");

        Long systemId = conversationService.appendMessage(
                conversationId, 1L, "任务已归档", "SYSTEM", null);

        assertNotNull(systemId);
        assertEquals("SYSTEM", jdbcTemplate.queryForObject(
                "SELECT msg_type FROM message WHERE id = ?", String.class, systemId));
        assertEquals("任务已归档", jdbcTemplate.queryForObject(
                "SELECT content FROM message WHERE id = ?", String.class, systemId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT last_msg_at FROM conversation WHERE id = ?", Object.class, conversationId));

        assertThrows(IllegalArgumentException.class, () -> conversationService.appendMessage(
                conversationId, 1L, "非法类型", "IMAGE", null));
        assertThrows(IllegalArgumentException.class, () -> conversationService.createOrJoin(
                "UNKNOWN", 9003L, 1L, "非法类型"));
        assertEquals(1, countAll("message"));
    }

    @Test
    void shouldExposeNotifyWebSocketEndpointAndPublishPayload() {
        assertNotNull(notifyWebSocketHandler);
        assertNotNull(webSocketConfig);

        SimpleUrlHandlerMapping mapping = applicationContext.getBean(
                "webSocketHandlerMapping", SimpleUrlHandlerMapping.class);
        assertNotNull(mapping);
        assertTrue(mapping.getUrlMap().containsKey("/ws/notify"),
                "urlMap=" + mapping.getUrlMap().keySet());

        Long conversationId = conversationService.createOrJoin("DIRECT", 9004L, 1L, "推送测试");
        List<String> received = new ArrayList<>();
        String topic = "/topic/conversation/" + conversationId;
        java.util.function.Consumer<String> listener = received::add;
        conversationPushHub.subscribe(topic, listener);
        try {
            conversationService.appendMessage(conversationId, 1L, "推送内容", "TEXT", null);
            conversationPushHub.publish(conversationId, Map.of("ping", "pong"));
        } finally {
            conversationPushHub.unsubscribe(topic, listener);
        }

        assertEquals(2, received.size());
        assertTrue(received.get(0).contains("推送内容"), received.get(0));
        assertTrue(received.get(1).contains("pong"), received.get(1));
        assertEquals(0, conversationPushHub.subscriberCount(conversationId));
    }

    private long unreadCount(Long conversationId, Long userId) {
        return conversationService.listMine(userId).stream()
                .filter(item -> item.id().equals(conversationId))
                .findFirst()
                .map(ConversationService.ConversationSummary::unreadCount)
                .orElseThrow();
    }

    private int countAll(String table) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
