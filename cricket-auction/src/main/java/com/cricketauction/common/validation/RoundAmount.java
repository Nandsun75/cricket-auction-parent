package com.cricketauction.common.validation;

/**
 * Round-number amount rule (ADR-0021): one non-zero digit followed only by zeros ({@code d * 10^n},
 * {@code d} in 1..9, {@code n >= 0}). Valid: 1, 5, 20, 500, 1_000, 2_000, 10_000, 1_000_000_000.
 * Invalid: 0, negatives, 15, 250, 1_500, 2_500, 7_001.
 */
public final class RoundAmount {

    public static final String MESSAGE = "must be a round number such as 1,000, 2,000 or 5,000";

    private RoundAmount() {
    }

    public static boolean isRound(long value) {
        if (value <= 0) {
            return false;
        }
        return Long.toString(value).matches("[1-9]0*");
    }
}
