package com.cricketauction.common.security;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT settings. {@code secret} is a Base64-encoded HMAC-SHA256 key of at least 32 bytes and must come from
 * the environment ({@code APP_JWT_SECRET}); it is never committed.
 */
@ConfigurationProperties("app.security.jwt")
public record JwtProperties(String secret, String issuer, Duration ttl) {

    public JwtProperties {
        if (issuer == null || issuer.isBlank()) {
            issuer = "cricket-auction";
        }
        if (ttl == null) {
            ttl = Duration.ofMinutes(15);
        }
    }
}
