package com.krikbuzz.live.chat;

import com.krikbuzz.live.ws.AppWebSocketProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Registers the dedicated /ws/chat endpoint without touching the existing ball socket (/ws).
 */
@Configuration
@EnableConfigurationProperties({AppChatProperties.class, AppWebSocketProperties.class})
public class ChatWebSocketConfig implements WebSocketConfigurer {

    private final ChatWebSocketHandler chatWebSocketHandler;
    private final ChatWebSocketHandshakeInterceptor handshakeInterceptor;
    private final AppWebSocketProperties webSocketProperties;

    public ChatWebSocketConfig(
            ChatWebSocketHandler chatWebSocketHandler,
            ChatWebSocketHandshakeInterceptor handshakeInterceptor,
            AppWebSocketProperties webSocketProperties
    ) {
        this.chatWebSocketHandler = chatWebSocketHandler;
        this.handshakeInterceptor = handshakeInterceptor;
        this.webSocketProperties = webSocketProperties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] origins = webSocketProperties.allowedOriginPatterns().toArray(String[]::new);
        registry.addHandler(chatWebSocketHandler, "/ws/chat")
                .addInterceptors(handshakeInterceptor)
                .setAllowedOriginPatterns(origins);
    }
}
