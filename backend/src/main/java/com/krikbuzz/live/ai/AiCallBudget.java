package com.krikbuzz.live.ai;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/**
 * Thread-safe non-blocking free-tier call budget for background AI commentary upgrades.
 * Enforces both a sliding per-minute ceiling and a minimum spacing between calls so
 * Gemini free-tier quota is never exhausted by rapid deliveries.
 */
@Component
public class AiCallBudget {

    private static final long ONE_MINUTE_NANOS = 60_000_000_000L;

    private final int maxCallsPerMinute;
    private final long minIntervalNanos;
    private final LongSupplier nanoTimeSupplier;
    private final Deque<Long> recentCalls = new ArrayDeque<>();
    private long lastCallNanos = 0L;
    private boolean hasCalled = false;

    @Autowired
    public AiCallBudget(AppAiProperties properties) {
        this(
                properties.commentary().maxCallsPerMinute(),
                properties.commentary().minIntervalMs() * 1_000_000L,
                System::nanoTime
        );
    }

    public AiCallBudget(int maxCallsPerMinute, long minIntervalNanos, LongSupplier nanoTimeSupplier) {
        if (maxCallsPerMinute <= 0) {
            throw new IllegalArgumentException("maxCallsPerMinute must be > 0");
        }
        if (minIntervalNanos < 0) {
            throw new IllegalArgumentException("minIntervalNanos must be >= 0");
        }
        this.maxCallsPerMinute = maxCallsPerMinute;
        this.minIntervalNanos = minIntervalNanos;
        this.nanoTimeSupplier = nanoTimeSupplier;
    }

    public synchronized boolean tryAcquire() {
        long now = nanoTimeSupplier.getAsLong();
        while (!recentCalls.isEmpty() && (now - recentCalls.peekFirst()) >= ONE_MINUTE_NANOS) {
            recentCalls.pollFirst();
        }
        if (recentCalls.size() >= maxCallsPerMinute) {
            return false;
        }
        if (hasCalled && (now - lastCallNanos) < minIntervalNanos) {
            return false;
        }
        recentCalls.addLast(now);
        lastCallNanos = now;
        hasCalled = true;
        return true;
    }
}
