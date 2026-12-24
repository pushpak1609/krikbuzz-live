package com.krikbuzz.live.ws;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@EnableConfigurationProperties(AppWebSocketProperties.class)
public class BallWebSocketConfig implements WebSocketConfigurer {

    private final BallWebSocketHandler ballWebSocketHandler;
    private final BallWebSocketHandshakeInterceptor handshakeInterceptor;
    private final AppWebSocketProperties properties;

    public BallWebSocketConfig(
            BallWebSocketHandler ballWebSocketHandler,
            BallWebSocketHandshakeInterceptor handshakeInterceptor,
            AppWebSocketProperties properties
    ) {
        this.ballWebSocketHandler = ballWebSocketHandler;
        this.handshakeInterceptor = handshakeInterceptor;
        this.properties = properties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] origins = properties.allowedOriginPatterns().toArray(String[]::new);
        registry.addHandler(ballWebSocketHandler, "/ws")
                .addInterceptors(handshakeInterceptor)
                .setAllowedOriginPatterns(origins);
    }
}
