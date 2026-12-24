package com.krikbuzz.live.ws;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.websocket")
public record AppWebSocketProperties(
        List<String> allowedOriginPatterns,
        int sendTimeLimitMs,
        int bufferSizeLimitBytes,
        int maxQueueMessages,
        int maxQueueBytes,
        int maxPendingLiveMessages
) {
    public AppWebSocketProperties {
        if (allowedOriginPatterns == null || allowedOriginPatterns.isEmpty()) {
            allowedOriginPatterns = List.of("*");
        }
        if (sendTimeLimitMs <= 0) {
            sendTimeLimitMs = 2000;
        }
        if (bufferSizeLimitBytes <= 0) {
            bufferSizeLimitBytes = 512 * 1024;
        }
        if (maxQueueMessages <= 0) {
            maxQueueMessages = 2048;
        }
        if (maxQueueBytes <= 0) {
            maxQueueBytes = 2 * 1024 * 1024;
        }
        if (maxPendingLiveMessages <= 0) {
            maxPendingLiveMessages = 512;
        }
    }
}
