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
import java.util.concurrent.ConcurrentHashMap;

@Component
public class BallWebSocketHandshakeInterceptor implements HandshakeInterceptor {

    static final String ATTR_MATCH_ID = "krikbuzz.matchId";
    static final String ATTR_SINCE = "krikbuzz.since";
    private static final long MATCH_EXISTS_CACHE_TTL_MS = 30_000L;

    private final MatchRepository matchRepository;
    private final ConcurrentHashMap<String, Long> knownMatchExpiryMs = new ConcurrentHashMap<>();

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

        if (!matchExists(trimmedMatchId)) {
            writeError(response, HttpStatus.NOT_FOUND, "not_found", "Match not found: " + trimmedMatchId);
            return false;
        }

        attributes.put(ATTR_MATCH_ID, trimmedMatchId);
        attributes.put(ATTR_SINCE, since);
        return true;
    }

    private boolean matchExists(String matchId) {
        long now = System.currentTimeMillis();
        Long cachedExpiry = knownMatchExpiryMs.get(matchId);
        if (cachedExpiry != null && now < cachedExpiry) {
            return true;
        }
        if (matchRepository.existsById(matchId)) {
            knownMatchExpiryMs.put(matchId, now + MATCH_EXISTS_CACHE_TTL_MS);
            return true;
        }
        knownMatchExpiryMs.remove(matchId);
        return false;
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
