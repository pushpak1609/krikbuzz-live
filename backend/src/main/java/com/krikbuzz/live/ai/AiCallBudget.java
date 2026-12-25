package com.krikbuzz.live.ai;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/**
 * Thread-safe non-blocking free-tier call budget for background AI commentary upgrades.
 * Enforces a sliding per-minute ceiling, a sliding 24-hour daily ceiling (leaving quota
 * for Ask, moderation, and innings summaries), and a minimum spacing between calls.
 */
@Component
public class AiCallBudget {

    private static final long ONE_MINUTE_NANOS = 60_000_000_000L;
    private static final long ONE_DAY_NANOS = 86_400_000_000_000L;

    private final int maxCallsPerMinute;
    private final int maxCallsPerDay;
    private final long minIntervalNanos;
    private final LongSupplier nanoTimeSupplier;
    private final Deque<Long> recentMinuteCalls = new ArrayDeque<>();
    private final Deque<Long> recentDayCalls = new ArrayDeque<>();
    private long lastCallNanos = 0L;
    private boolean hasCalled = false;

    @Autowired
    public AiCallBudget(AppAiProperties properties) {
        this(
                properties.commentary().maxCallsPerMinute(),
                properties.commentary().maxCallsPerDay(),
                properties.commentary().minIntervalMs() * 1_000_000L,
                System::nanoTime
        );
    }

    public AiCallBudget(int maxCallsPerMinute, long minIntervalNanos, LongSupplier nanoTimeSupplier) {
        this(maxCallsPerMinute, Integer.MAX_VALUE, minIntervalNanos, nanoTimeSupplier);
    }

    public AiCallBudget(
            int maxCallsPerMinute,
            int maxCallsPerDay,
            long minIntervalNanos,
            LongSupplier nanoTimeSupplier
    ) {
        if (maxCallsPerMinute <= 0) {
            throw new IllegalArgumentException("maxCallsPerMinute must be > 0");
        }
        if (maxCallsPerDay <= 0) {
            throw new IllegalArgumentException("maxCallsPerDay must be > 0");
        }
        if (minIntervalNanos < 0) {
            throw new IllegalArgumentException("minIntervalNanos must be >= 0");
        }
        this.maxCallsPerMinute = maxCallsPerMinute;
        this.maxCallsPerDay = maxCallsPerDay;
        this.minIntervalNanos = minIntervalNanos;
        this.nanoTimeSupplier = nanoTimeSupplier;
    }

    public synchronized boolean tryAcquire() {
        long now = nanoTimeSupplier.getAsLong();
        pruneExpired(now);
        if (recentDayCalls.size() >= maxCallsPerDay) {
            return false;
        }
        if (recentMinuteCalls.size() >= maxCallsPerMinute) {
            return false;
        }
        if (hasCalled && (now - lastCallNanos) < minIntervalNanos) {
            return false;
        }
        recentMinuteCalls.addLast(now);
        recentDayCalls.addLast(now);
        lastCallNanos = now;
        hasCalled = true;
        return true;
    }

    public synchronized boolean isDailyLimitReached() {
        pruneExpired(nanoTimeSupplier.getAsLong());
        return recentDayCalls.size() >= maxCallsPerDay;
    }

    private void pruneExpired(long now) {
        while (!recentMinuteCalls.isEmpty() && (now - recentMinuteCalls.peekFirst()) >= ONE_MINUTE_NANOS) {
            recentMinuteCalls.pollFirst();
        }
        while (!recentDayCalls.isEmpty() && (now - recentDayCalls.peekFirst()) >= ONE_DAY_NANOS) {
            recentDayCalls.pollFirst();
        }
    }
}
