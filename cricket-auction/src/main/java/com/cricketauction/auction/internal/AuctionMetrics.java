package com.cricketauction.auction.internal;

import com.cricketauction.common.metrics.BusinessMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Counters for the auction lifecycle (Grafana "CricketAuction app activity"). Each is counted only after its
 * transaction commits, so a rolled-back create, start, complete or delete is never counted.
 */
@Component
class AuctionMetrics {

    static final String LIFECYCLE = BusinessMetrics.PREFIX + "auctions.lifecycle";
    static final String DURATION = BusinessMetrics.PREFIX + "auctions.live.duration";
    static final String STARTED_EARLY = BusinessMetrics.PREFIX + "auctions.started.early";

    private final Counter created;
    private final Counter started;
    private final Counter startedEarly;
    private final Counter completed;
    private final Counter deleted;
    private final Timer liveDuration;

    AuctionMetrics(MeterRegistry registry) {
        this.created = lifecycle(registry, "created");
        this.started = lifecycle(registry, "started");
        this.startedEarly = Counter.builder(STARTED_EARLY)
                .description("Auctions started before their scheduled start").register(registry);
        this.completed = lifecycle(registry, "completed");
        this.deleted = lifecycle(registry, "deleted");
        this.liveDuration = Timer.builder(DURATION)
                .description("Time from Start to Complete of an auction")
                .register(registry);
    }

    /** For unit tests that construct services by hand. */
    static AuctionMetrics noop() {
        return new AuctionMetrics(new SimpleMeterRegistry());
    }

    private static Counter lifecycle(MeterRegistry registry, String event) {
        return Counter.builder(LIFECYCLE).description("Auction lifecycle events: created, started, completed, deleted")
                .tag("event", event).register(registry);
    }

    void created() {
        BusinessMetrics.afterCommit(created::increment);
    }

    void started(boolean early) {
        BusinessMetrics.afterCommit(() -> {
            started.increment();
            if (early) {
                startedEarly.increment();
            }
        });
    }

    void completed(Duration live) {
        BusinessMetrics.afterCommit(() -> {
            completed.increment();
            if (live != null && !live.isNegative()) {
                liveDuration.record(live);
            }
        });
    }

    void deleted() {
        BusinessMetrics.afterCommit(deleted::increment);
    }
}
