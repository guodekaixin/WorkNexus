package com.worknexus.api.chat;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 注册 /ws/notify WebSocket 端点，本机演示允许全部 origin，不强制认证。
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    public static final String NOTIFY_ENDPOINT = "/ws/notify";

    private final NotifyWebSocketHandler notifyWebSocketHandler;

    public WebSocketConfig(NotifyWebSocketHandler notifyWebSocketHandler) {
        this.notifyWebSocketHandler = notifyWebSocketHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(notifyWebSocketHandler, NOTIFY_ENDPOINT)
                .setAllowedOriginPatterns("*");
    }
}
