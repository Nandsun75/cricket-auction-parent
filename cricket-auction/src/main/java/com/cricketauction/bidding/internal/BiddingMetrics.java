package com.cricketauction.bidding.internal;

import com.cricketauction.common.metrics.BusinessMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Live auction activity for Grafana: bids by outcome, lots opened, sold and unsold, sale prices, and the people
 * watching live auctions right now (open live-update streams). Tags hold only fixed values (outcome, event).
 */
@Component
class BiddingMetrics {

    static final String BIDS = BusinessMetrics.PREFIX + "bids";
    static final String LOTS = BusinessMetrics.PREFIX + "lots";
    static final String SOLD_PRICE = BusinessMetrics.PREFIX + "lots.sold.price";
    static final String SOLD_BIDS = BusinessMetrics.PREFIX + "lots.sold.bids";
    static final String VIEWERS = BusinessMetrics.PREFIX + "live.viewers";
    static final String WATCHED_AUCTIONS = BusinessMetrics.PREFIX + "live.auctions.watched";

    private final MeterRegistry registry;
    private final Counter opened;
    private final Counter sold;
    private final Counter unsold;
    private final DistributionSummary soldPrice;
    private final DistributionSummary soldBids;

    BiddingMetrics(MeterRegistry registry, LiveSseHub hub) {
        this.registry = registry;
        this.opened = lot(registry, "opened");
        this.sold = lot(registry, "sold");
        this.unsold = lot(registry, "unsold");
        this.soldPrice = DistributionSummary.builder(SOLD_PRICE).baseUnit("points")
                .description("Price of each sold player").register(registry);
        this.soldBids = DistributionSummary.builder(SOLD_BIDS).baseUnit("bids")
                .description("Bids placed on each sold player").register(registry);
        Gauge.builder(VIEWERS, hub::totalConnections)
                .description("Open live-update streams (people watching a live auction now)").register(registry);
        Gauge.builder(WATCHED_AUCTIONS, hub::watchedAuctions)
                .description("Auctions with at least one open live-update stream").register(registry);
    }

    /** For unit tests that construct services by hand. */
    static BiddingMetrics noop(LiveSseHub hub) {
        return new BiddingMetrics(new SimpleMeterRegistry(), hub);
    }

    private static Counter lot(MeterRegistry registry, String event) {
        return Counter.builder(LOTS).description("Lots opened, sold and unsold").tag("event", event)
                .register(registry);
    }

    /** {@code outcome}: accepted, already_leading, or the error code of the rejection in lower case. */
    void bid(String outcome) {
        Counter.builder(BIDS).description("Bids by outcome").tag("outcome", outcome).register(registry).increment();
    }

    void lotOpened() {
        opened.increment();
    }

    void lotSold(long price, int bids) {
        sold.increment();
        soldPrice.record(price);
        soldBids.record(bids);
    }

    void lotUnsold() {
        unsold.increment();
    }
}
