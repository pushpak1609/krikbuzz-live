package com.krikbuzz.live.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.chat")
public record AppChatProperties(
        int rateLimitMaxMessages,
        int rateLimitWindowSeconds,
        int maxMessageLength,
        int defaultHistoryLimit,
        int maxHistoryLimit,
        GeminiProperties gemini
) {
    public AppChatProperties {
        if (rateLimitMaxMessages <= 0) {
            rateLimitMaxMessages = 5;
        }
        if (rateLimitWindowSeconds <= 0) {
            rateLimitWindowSeconds = 10;
        }
        if (maxMessageLength <= 0) {
            maxMessageLength = 500;
        }
        if (defaultHistoryLimit <= 0) {
            defaultHistoryLimit = 50;
        }
        if (maxHistoryLimit <= 0) {
            maxHistoryLimit = 100;
        }
        if (gemini == null) {
            gemini = new GeminiProperties("", "gemini-3.5-flash-lite", 1200, "https://generativelanguage.googleapis.com");
        }
    }

    public record GeminiProperties(
            String apiKey,
            String model,
            int timeoutMs,
            String baseUrl
    ) {
        public GeminiProperties {
            if (apiKey == null) {
                apiKey = "";
            }
            if (model == null || model.isBlank()) {
                model = "gemini-3.5-flash-lite";
            }
            if (timeoutMs <= 0) {
                timeoutMs = 1200;
            }
            if (baseUrl == null || baseUrl.isBlank()) {
                baseUrl = "https://generativelanguage.googleapis.com";
            }
        }

        public boolean isConfigured() {
            return !apiKey.isBlank();
        }
    }
}
