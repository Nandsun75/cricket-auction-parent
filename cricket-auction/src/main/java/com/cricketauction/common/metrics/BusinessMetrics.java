package com.cricketauction.common.metrics;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Shared conventions for the business metrics each module records (Micrometer, exposed on
 * {@code /actuator/prometheus}). Every metric name starts with {@link #PREFIX}; tag values come from fixed sets
 * (statuses, error codes, outcomes), never from ids, names or phone numbers.
 */
public final class BusinessMetrics {

    /** Micrometer name prefix; Prometheus shows {@code cricket.auth.logins} as {@code cricket_auth_logins_total}. */
    public static final String PREFIX = "cricket.";

    private BusinessMetrics() {
    }

    /**
     * Runs {@code record} after the current transaction commits, so a rolled-back change is never counted; runs it at
     * once when no transaction is active.
     */
    public static void afterCommit(Runnable record) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            record.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                record.run();
            }
        });
    }

    /** A bounded tag value from an error code: {@code OTP_RATE_LIMITED} becomes {@code otp_rate_limited}. */
    public static String outcome(String errorCode) {
        return errorCode == null || errorCode.isBlank() ? "error" : errorCode.toLowerCase(java.util.Locale.ROOT);
    }
}
