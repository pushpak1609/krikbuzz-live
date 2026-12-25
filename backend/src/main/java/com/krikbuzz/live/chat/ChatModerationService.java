package com.krikbuzz.live.chat;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Moderates fan chat messages via Gemini API when configured (strictly capped around 1.2s),
 * and falls back transparently to the local multilingual blocklist if Gemini is unconfigured,
 * times out, hits quota, or returns an unexpected response.
 */
@Service
public class ChatModerationService {

    private static final Logger log = LoggerFactory.getLogger(ChatModerationService.class);
    static final long DEFAULT_TIMEOUT_MS = 1200L;

    private final GeminiModerationClient geminiClient;
    private final LocalChatBlocklist localBlocklist;
    private final long geminiTimeoutMs;
    private final ExecutorService moderationExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public ChatModerationService(
            GeminiModerationClient geminiClient,
            LocalChatBlocklist localBlocklist,
            AppChatProperties chatProperties
    ) {
        this(geminiClient, localBlocklist, chatProperties.gemini().timeoutMs());
    }

    public ChatModerationService(GeminiModerationClient geminiClient, LocalChatBlocklist localBlocklist) {
        this(geminiClient, localBlocklist, DEFAULT_TIMEOUT_MS);
    }

    public ChatModerationService(
            GeminiModerationClient geminiClient,
            LocalChatBlocklist localBlocklist,
            long geminiTimeoutMs
    ) {
        this.geminiClient = geminiClient;
        this.localBlocklist = localBlocklist;
        this.geminiTimeoutMs = geminiTimeoutMs > 0 ? geminiTimeoutMs : DEFAULT_TIMEOUT_MS;
    }

    public ModerationOutcome moderate(String messageText) {
        if (geminiClient.isConfigured()) {
            Future<GeminiModerationClient.ModerationVerdict> future =
                    moderationExecutor.submit(() -> geminiClient.check(messageText));
            try {
                GeminiModerationClient.ModerationVerdict verdict =
                        future.get(geminiTimeoutMs, TimeUnit.MILLISECONDS);
                return new ModerationOutcome(
                        verdict.allowed(),
                        Source.GEMINI,
                        verdict.allowed() ? null : sanitizeReason(verdict.reason())
                );
            } catch (TimeoutException ex) {
                future.cancel(true);
                log.warn("Gemini moderation timed out after {}ms; falling back to local blocklist",
                        geminiTimeoutMs);
            } catch (InterruptedException ex) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                log.warn("Gemini moderation interrupted; falling back to local blocklist");
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                log.warn("Gemini moderation unavailable ({}); falling back to local blocklist",
                        cause.getMessage());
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

    @PreDestroy
    public void shutdown() {
        moderationExecutor.shutdownNow();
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
