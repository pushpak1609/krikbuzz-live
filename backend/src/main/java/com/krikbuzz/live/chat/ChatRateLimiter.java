package com.krikbuzz.live.chat;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Thread-safe sliding-window per-user rate limiter (default: 5 messages per 10 seconds).
 * Uses ConcurrentHashMap.compute() so concurrent bursts from the same user are serialized
 * atomically per key without locking unrelated users.
 */
@Component
public class ChatRateLimiter {

    private static final int CLEANUP_EVERY_N_CALLS = 256;

    private final int maxMessages;
    private final long windowNanos;
    private final LongSupplier nanoTimeSupplier;
    private final ConcurrentHashMap<Long, Deque<Long>> windows = new ConcurrentHashMap<>();
    private final AtomicInteger callsSinceCleanup = new AtomicInteger();

    @Autowired
    public ChatRateLimiter(AppChatProperties properties) {
        this(
                properties.rateLimitMaxMessages(),
                properties.rateLimitWindowSeconds() * 1_000_000_000L,
                System::nanoTime
        );
    }

    public ChatRateLimiter(int maxMessages, long windowNanos, LongSupplier nanoTimeSupplier) {
        if (maxMessages <= 0) {
            throw new IllegalArgumentException("maxMessages must be > 0");
        }
        if (windowNanos <= 0) {
            throw new IllegalArgumentException("windowNanos must be > 0");
        }
        this.maxMessages = maxMessages;
        this.windowNanos = windowNanos;
        this.nanoTimeSupplier = nanoTimeSupplier;
    }

    public RateLimitResult tryAcquire(long userId) {
        long now = nanoTimeSupplier.getAsLong();
        RateLimitResult[] outcome = new RateLimitResult[1];

        windows.compute(userId, (ignored, existing) -> {
            Deque<Long> timestamps = existing != null ? existing : new ArrayDeque<>(maxMessages);
            evictExpired(timestamps, now);

            if (timestamps.size() >= maxMessages) {
                long oldest = timestamps.peekFirst();
                long remainingNanos = Math.max(1L, windowNanos - (now - oldest));
                long retryAfterSeconds = Math.max(1L, (remainingNanos + 999_999_999L) / 1_000_000_000L);
                outcome[0] = RateLimitResult.rejected(retryAfterSeconds);
                return timestamps;
            }

            timestamps.addLast(now);
            outcome[0] = RateLimitResult.allowed();
            return timestamps;
        });

        if (callsSinceCleanup.incrementAndGet() >= CLEANUP_EVERY_N_CALLS) {
            callsSinceCleanup.set(0);
            cleanupIdleUsers(now);
        }

        return outcome[0];
    }

    private void evictExpired(Deque<Long> timestamps, long now) {
        while (!timestamps.isEmpty() && (now - timestamps.peekFirst()) >= windowNanos) {
            timestamps.pollFirst();
        }
    }

    private void cleanupIdleUsers(long now) {
        Iterator<Map.Entry<Long, Deque<Long>>> it = windows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Deque<Long>> entry = it.next();
            windows.computeIfPresent(entry.getKey(), (k, deque) -> {
                evictExpired(deque, now);
                return deque.isEmpty() ? null : deque;
            });
        }
    }

    public record RateLimitResult(boolean isAllowed, long retryAfterSeconds) {
        static RateLimitResult allowed() {
            return new RateLimitResult(true, 0L);
        }

        static RateLimitResult rejected(long retryAfterSeconds) {
            return new RateLimitResult(false, retryAfterSeconds);
        }
    }
}
