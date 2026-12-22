package com.krikbuzz.live.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.security")
public record AppSecurityProperties(
        String jwtSecret,
        long jwtExpirationSeconds,
        String adminEmail,
        String adminPassword,
        String adminName
) {
    public AppSecurityProperties {
        if (jwtExpirationSeconds <= 0) {
            jwtExpirationSeconds = 86400;
        }
        if (adminName == null || adminName.isBlank()) {
            adminName = "Admin";
        }
    }
}
