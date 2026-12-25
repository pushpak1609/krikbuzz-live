package com.krikbuzz.live.chat;

public interface GeminiModerationClient {

    boolean isConfigured();

    ModerationVerdict check(String messageText);

    record ModerationVerdict(boolean allowed, String reason) {
    }
}
