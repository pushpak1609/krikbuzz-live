package com.krikbuzz.live.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.ai")
public record AppAiProperties(
        CommentaryProperties commentary,
        AskProperties ask,
        SummaryProperties summary,
        GeminiProperties gemini
) {
    public AppAiProperties {
        if (commentary == null) {
            commentary = new CommentaryProperties(true, 5, 10000, 12000, 12, 350);
        }
        if (ask == null) {
            ask = new AskProperties(5, 60, 250);
        }
        if (summary == null) {
            summary = new SummaryProperties(true);
        }
        if (gemini == null) {
            gemini = new GeminiProperties("", "gemini-3.5-flash-lite", 2500, "https://generativelanguage.googleapis.com");
        }
    }

    public record CommentaryProperties(
            boolean enabled,
            int maxCallsPerMinute,
            long minIntervalMs,
            long batchIntervalMs,
            int maxBatchSize,
            int maxCallsPerDay
    ) {
        public CommentaryProperties {
            if (maxCallsPerMinute <= 0) {
                maxCallsPerMinute = 5;
            }
            if (minIntervalMs < 0) {
                minIntervalMs = 0;
            }
            if (batchIntervalMs <= 0) {
                batchIntervalMs = 12000;
            }
            if (maxBatchSize <= 0) {
                maxBatchSize = 12;
            }
            if (maxCallsPerDay <= 0) {
                maxCallsPerDay = 350;
            }
        }
    }

    public record AskProperties(
            int rateLimitMaxRequests,
            int rateLimitWindowSeconds,
            int maxQuestionLength
    ) {
        public AskProperties {
            if (rateLimitMaxRequests <= 0) {
                rateLimitMaxRequests = 5;
            }
            if (rateLimitWindowSeconds <= 0) {
                rateLimitWindowSeconds = 60;
            }
            if (maxQuestionLength <= 0) {
                maxQuestionLength = 250;
            }
        }
    }

    public record SummaryProperties(boolean enabled) {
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
                timeoutMs = 2500;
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
