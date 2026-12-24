package com.krikbuzz.live.ws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class BallWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(BallWebSocketHandler.class);

    private final BallWebSocketHub hub;

    public BallWebSocketHandler(BallWebSocketHub hub) {
        this.hub = hub;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Object matchIdAttr = session.getAttributes().get(BallWebSocketHandshakeInterceptor.ATTR_MATCH_ID);
        Object sinceAttr = session.getAttributes().get(BallWebSocketHandshakeInterceptor.ATTR_SINCE);

        if (!(matchIdAttr instanceof String matchId) || !(sinceAttr instanceof Integer since)) {
            log.warn("Closing WebSocket session {} missing validated handshake attributes", session.getId());
            hub.closeQuietly(session, CloseStatus.BAD_DATA);
            return;
        }

        hub.registerAndReplay(session, matchId, since);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket transport error on session {}: {}", session.getId(), exception.getMessage());
        hub.removeSession(session.getId(), CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        hub.removeSession(session.getId(), status);
    }
}
