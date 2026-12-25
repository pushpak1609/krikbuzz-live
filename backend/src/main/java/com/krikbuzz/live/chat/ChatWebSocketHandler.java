package com.krikbuzz.live.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

    private final ChatWebSocketHub hub;

    public ChatWebSocketHandler(ChatWebSocketHub hub) {
        this.hub = hub;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Object matchIdAttr = session.getAttributes().get(ChatWebSocketHandshakeInterceptor.ATTR_MATCH_ID);
        if (!(matchIdAttr instanceof String matchId)) {
            log.warn("Closing chat WebSocket session {} missing matchId attribute", session.getId());
            hub.closeQuietly(session, CloseStatus.BAD_DATA);
            return;
        }
        hub.register(session, matchId);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("Chat WebSocket transport error on session {}: {}", session.getId(), exception.getMessage());
        hub.removeSession(session.getId(), CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        hub.removeSession(session.getId(), status);
    }
}
