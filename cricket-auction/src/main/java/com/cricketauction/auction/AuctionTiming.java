package com.cricketauction.auction;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Timing projection of an auction for responses (FEAT-002 BR-16).
 * Derived purely from the auction's status, timestamps and the server clock; never stored.
 */
public sealed interface AuctionTiming permits AuctionTiming.Draft, AuctionTiming.Live, AuctionTiming.Completed {

    Instant scheduledStartAt();

    record Draft(Instant scheduledStartAt, Instant serverTime, boolean delayed, long delaySeconds)
            implements AuctionTiming {
    }

    record Live(Instant scheduledStartAt, Instant startedAt) implements AuctionTiming {
    }

    record Completed(Instant scheduledStartAt, Instant startedAt, Instant completedAt) implements AuctionTiming {
    }

    static AuctionTiming of(AuctionStatus status, Instant scheduledStartAt, Instant startedAt,
                            Instant completedAt, Instant now) {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(scheduledStartAt, "scheduledStartAt");
        Objects.requireNonNull(now, "now");
        return switch (status) {
            case DRAFT -> {
                boolean delayed = now.isAfter(scheduledStartAt);
                long delaySeconds = delayed ? Duration.between(scheduledStartAt, now).getSeconds() : 0L;
                yield new Draft(scheduledStartAt, now, delayed, delaySeconds);
            }
            case LIVE -> new Live(scheduledStartAt, Objects.requireNonNull(startedAt, "startedAt"));
            case COMPLETED -> new Completed(
                    scheduledStartAt,
                    Objects.requireNonNull(startedAt, "startedAt"),
                    Objects.requireNonNull(completedAt, "completedAt"));
        };
    }
}
