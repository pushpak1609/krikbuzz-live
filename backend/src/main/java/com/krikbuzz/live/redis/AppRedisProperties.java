package com.krikbuzz.live.redis;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.redis")
public record AppRedisProperties(
        String url,
        String channelPrefix,
        String instanceId,
        long reconnectIntervalMs,
        int presenceTtlSeconds,
        long presenceHeartbeatMs
) {
    public AppRedisProperties {
        if (channelPrefix == null || channelPrefix.isBlank()) {
            channelPrefix = "krikbuzz";
        } else {
            channelPrefix = channelPrefix.trim();
        }
        if (instanceId == null) {
            instanceId = "";
        } else {
            instanceId = instanceId.trim();
        }
        if (reconnectIntervalMs <= 0) {
            reconnectIntervalMs = 2000L;
        }
        if (presenceTtlSeconds <= 0) {
            presenceTtlSeconds = 15;
        }
        if (presenceHeartbeatMs <= 0) {
            presenceHeartbeatMs = 5000L;
        }
    }

    public boolean isEnabled() {
        return url != null && !url.isBlank();
    }

    public String matchEventsChannel() {
        return channelPrefix + ":match-events";
    }

    public String chatEventsChannel() {
        return channelPrefix + ":chat-events";
    }
}
