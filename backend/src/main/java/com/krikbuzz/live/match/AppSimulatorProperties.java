package com.krikbuzz.live.match;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.simulator")
public record AppSimulatorProperties(
        boolean enabled,
        String matchId,
        long intervalMs,
        int retainCycles
) {
    public AppSimulatorProperties {
        if (matchId == null || matchId.isBlank()) {
            matchId = "demo";
        }
        if (intervalMs <= 0) {
            intervalMs = 2500L;
        }
        if (retainCycles < 1) {
            retainCycles = 5;
        }
    }
}
