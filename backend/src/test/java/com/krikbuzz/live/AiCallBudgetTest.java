package com.krikbuzz.live;

import com.krikbuzz.live.ai.AiCallBudget;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class AiCallBudgetTest {

    @Test
    void enforcesMinIntervalAndMaxCallsPerMinute() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AiCallBudget budget = new AiCallBudget(2, 4_000_000_000L, clock::get);

        // First call allowed immediately
        assertThat(budget.tryAcquire()).isTrue();
        // Too soon (only 2s elapsed, min interval is 4s)
        clock.addAndGet(2_000_000_000L);
        assertThat(budget.tryAcquire()).isFalse();
        // After 4s total, second call allowed
        clock.addAndGet(2_000_000_000L);
        assertThat(budget.tryAcquire()).isTrue();
        // Even after 10s, RPM limit (2/min) blocks third call
        clock.addAndGet(10_000_000_000L);
        assertThat(budget.tryAcquire()).isFalse();
        // Once the first call falls outside the 60s window, allowed again
        clock.addAndGet(50_000_000_000L);
        assertThat(budget.tryAcquire()).isTrue();
    }
}
