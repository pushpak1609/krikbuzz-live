package com.krikbuzz.live.push;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.push")
public record AppPushProperties(
        boolean enabled,
        String vapidPublicKey,
        String vapidPrivateKey,
        String vapidSubject,
        int minIntervalSeconds,
        int maxSubscriptions,
        int maxConcurrentSends,
        int httpTimeoutMs,
        int pageSize
) {
    public AppPushProperties {
        if (vapidPublicKey == null) vapidPublicKey = "";
        if (vapidPrivateKey == null) vapidPrivateKey = "";
        if (vapidSubject == null || vapidSubject.isBlank()) {
            vapidSubject = "mailto:noreply@krikbuzz.live";
        }
        if (minIntervalSeconds < 1) minIntervalSeconds = 60;
        if (maxSubscriptions < 1) maxSubscriptions = 5000;
        if (maxConcurrentSends < 1) maxConcurrentSends = 8;
        if (httpTimeoutMs < 500) httpTimeoutMs = 5000;
        if (pageSize < 1) pageSize = 100;
    }

    public boolean isConfigured() {
        return enabled && !vapidPublicKey.isBlank() && !vapidPrivateKey.isBlank();
    }
}
