package com.krikbuzz.live.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Moderates fan chat messages via Gemini API when configured, and falls back
 * transparently to the local multilingual blocklist if Gemini is unconfigured,
 * times out, hits quota, or returns an unexpected response.
 */
@Service
public class ChatModerationService {

    private static final Logger log = LoggerFactory.getLogger(ChatModerationService.class);

    private final GeminiModerationClient geminiClient;
    private final LocalChatBlocklist localBlocklist;

    public ChatModerationService(GeminiModerationClient geminiClient, LocalChatBlocklist localBlocklist) {
        this.geminiClient = geminiClient;
        this.localBlocklist = localBlocklist;
    }

    public ModerationOutcome moderate(String messageText) {
        if (geminiClient.isConfigured()) {
            try {
                GeminiModerationClient.ModerationVerdict verdict = geminiClient.check(messageText);
                return new ModerationOutcome(
                        verdict.allowed(),
                        Source.GEMINI,
                        verdict.allowed() ? null : sanitizeReason(verdict.reason())
                );
            } catch (Exception ex) {
                log.warn("Gemini moderation unavailable ({}); falling back to local blocklist",
                        ex.getMessage());
            }
        }

        boolean blocked = localBlocklist.isBlocked(messageText);
        return new ModerationOutcome(
                !blocked,
                Source.LOCAL_BLOCKLIST,
                blocked ? "Message contains inappropriate or abusive language" : null
        );
    }

    private static String sanitizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "Message was blocked for violating chat guidelines";
        }
        String trimmed = reason.trim();
        return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
    }

    public enum Source {
        GEMINI,
        LOCAL_BLOCKLIST
    }

    public record ModerationOutcome(boolean allowed, Source source, String reason) {
    }
}
