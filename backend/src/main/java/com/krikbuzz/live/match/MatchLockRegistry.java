package com.krikbuzz.live.match;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Shared per-match lock registry so the ball simulator and prediction locking
 * execute atomically with respect to each other.
 */
@Component
public class MatchLockRegistry {

    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    public Object lockFor(String matchId) {
        return locks.computeIfAbsent(matchId, ignored -> new Object());
    }

    public <T> T withLock(String matchId, Supplier<T> action) {
        synchronized (lockFor(matchId)) {
            return action.get();
        }
    }
}
