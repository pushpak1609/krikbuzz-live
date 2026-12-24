package com.krikbuzz.live.ws;

import com.krikbuzz.live.match.MatchRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Component
public class BallWebSocketHandshakeInterceptor implements HandshakeInterceptor {

    static final String ATTR_MATCH_ID = "krikbuzz.matchId";
    static final String ATTR_SINCE = "krikbuzz.since";

    private final MatchRepository matchRepository;

    public BallWebSocketHandshakeInterceptor(MatchRepository matchRepository) {
        this.matchRepository = matchRepository;
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes
    ) throws IOException {
        MultiValueMap<String, String> params = UriComponentsBuilder.fromUri(request.getURI())
                .build()
                .getQueryParams();

        String matchId = params.getFirst("matchId");
        if (matchId == null || matchId.isBlank()) {
            writeError(response, HttpStatus.BAD_REQUEST, "bad_request", "matchId query parameter is required");
            return false;
        }
        String trimmedMatchId = matchId.trim();

        String sinceParam = params.getFirst("since");
        int since = 0;
        if (sinceParam != null && !sinceParam.isBlank()) {
            try {
                since = Integer.parseInt(sinceParam.trim());
            } catch (NumberFormatException ex) {
                writeError(response, HttpStatus.BAD_REQUEST, "bad_request", "since must be a valid integer");
                return false;
            }
            if (since < 0) {
                writeError(response, HttpStatus.BAD_REQUEST, "bad_request", "since must be >= 0");
                return false;
            }
        }

        if (!matchRepository.existsById(trimmedMatchId)) {
            writeError(response, HttpStatus.NOT_FOUND, "not_found", "Match not found: " + trimmedMatchId);
            return false;
        }

        attributes.put(ATTR_MATCH_ID, trimmedMatchId);
        attributes.put(ATTR_SINCE, since);
        return true;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Exception exception
    ) {
        // Nothing to do after handshake
    }

    private static void writeError(
            ServerHttpResponse response,
            HttpStatus status,
            String error,
            String message
    ) throws IOException {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"error\":\"" + error + "\",\"message\":\"" + message.replace("\"", "\\\"") + "\"}";
        response.getBody().write(body.getBytes(StandardCharsets.UTF_8));
    }
}
