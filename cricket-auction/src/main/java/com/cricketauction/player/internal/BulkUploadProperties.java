package com.cricketauction.player.internal;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.convert.DurationUnit;

/**
 * Player bulk upload job settings (FEAT-005).
 *
 * @param batchSize  rows per import transaction; each batch takes {@code AuctionGuard.lockForAdd} (D-8, D-9)
 * @param batchDelayMs test-only pause in milliseconds after every batch ({@code batch-delay-ms}) so a job can be
 *                   seen {@code RUNNING}; must stay 0 outside
 *                   the local and test profiles ({@link BulkUploadStartupCheck})
 * @param staleAfter a {@code RUNNING} job whose heartbeat is older than this is treated as stopped and marked
 *                   {@code FAILED} (BR-9; the app runs more than one copy)
 */
@ConfigurationProperties("app.player.bulk")
record BulkUploadProperties(
        @DefaultValue("100") int batchSize,
        @DefaultValue("0") @DurationUnit(ChronoUnit.MILLIS) Duration batchDelayMs,
        @DefaultValue("2m") Duration staleAfter) {

    BulkUploadProperties {
        if (batchSize <= 0) {
            batchSize = 100;
        }
        if (batchDelayMs == null || batchDelayMs.isNegative()) {
            batchDelayMs = Duration.ZERO;
        }
        if (staleAfter == null || staleAfter.isZero() || staleAfter.isNegative()) {
            staleAfter = Duration.ofMinutes(2);
        }
    }
}
