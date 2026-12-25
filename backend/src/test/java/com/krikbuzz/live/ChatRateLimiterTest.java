package com.krikbuzz.live;

import com.krikbuzz.live.chat.ChatRateLimiter;
import com.krikbuzz.live.chat.ChatRateLimiter.RateLimitResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class ChatRateLimiterTest {

    @Test
    void allowsFiveMessagesPerTenSecondsAndRecoversAfterWindow() {
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        ChatRateLimiter limiter = new ChatRateLimiter(5, 10_000_000_000L, clockNanos::get);

        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAcquire(1L).isAllowed()).isTrue();
            clockNanos.addAndGet(500_000_000L);
        }

        // 6th message at t=3.5s -> rejected with Retry-After >= 1s
        RateLimitResult blocked = limiter.tryAcquire(1L);
        assertThat(blocked.isAllowed()).isFalse();
        assertThat(blocked.retryAfterSeconds()).isBetween(7L, 8L);

        // Separate user is unaffected
        assertThat(limiter.tryAcquire(2L).isAllowed()).isTrue();

        // Advance past the first message's 10s window (t=11.0s)
        clockNanos.set(11_000_000_000L);
        assertThat(limiter.tryAcquire(1L).isAllowed()).isTrue();
        // Still 5 within [1.5s..11.0s] -> next is rejected
        assertThat(limiter.tryAcquire(1L).isAllowed()).isFalse();
    }

    @Test
    void concurrentBurstStrictlyAllowsOnlyFiveMessagesPerUser() throws Exception {
        ChatRateLimiter limiter = new ChatRateLimiter(5, 10_000_000_000L, () -> 5_000_000_000L);

        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    if (limiter.tryAcquire(42L).isAllowed()) {
                        allowed.incrementAndGet();
                    } else {
                        rejected.incrementAndGet();
                    }
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
        }

        assertThat(allowed.get()).isEqualTo(5);
        assertThat(rejected.get()).isEqualTo(threads - 5);
    }
}
