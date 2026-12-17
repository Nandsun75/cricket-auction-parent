package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.metrics.BusinessMetrics;
import com.cricketauction.common.metrics.StatusCountGauges;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Auctions by status ({@code cricket_auctions{status="draft|live|completed"}}), read from the database. */
@Component
class AuctionStatsGauges {

    static final String AUCTIONS = BusinessMetrics.PREFIX + "auctions";

    private final JdbcClient jdbc;

    AuctionStatsGauges(JdbcClient jdbc, Clock clock, MeterRegistry registry,
                       @Value("${app.metrics.db-refresh:30s}") Duration refresh) {
        this.jdbc = jdbc;
        StatusCountGauges.register(registry, clock, refresh, AUCTIONS, "Auctions by status", "status",
                Arrays.stream(AuctionStatus.values()).map(Enum::name).toList(), this::countByStatus);
    }

    Map<String, Long> countByStatus() {
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("select status, count(*) as n from auction_auction group by status")
                .query(rs -> {
                    counts.put(rs.getString("status"), rs.getLong("n"));
                });
        return counts;
    }
}
