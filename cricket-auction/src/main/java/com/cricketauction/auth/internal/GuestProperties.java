package com.cricketauction.auth.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Guest auctioneer limits (FEAT-029, ADR-0026) under {@code app.auth.guest}. The clean-up schedule itself is
 * {@code app.auth.guest.cleanup-cron} (read by {@link GuestCleanupJob}; {@code -} switches it off).
 */
@ConfigurationProperties("app.auth.guest")
public record GuestProperties(
        @DefaultValue("5") int maxPerIpPerDay,
        @DefaultValue("50") int lookupsPerDay,
        @DefaultValue("30d") Duration inactiveLifetime) {
}
