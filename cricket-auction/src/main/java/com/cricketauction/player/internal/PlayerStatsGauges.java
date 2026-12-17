package com.cricketauction.player.internal;

import com.cricketauction.common.metrics.BusinessMetrics;
import com.cricketauction.common.metrics.CachedSnapshot;
import com.cricketauction.common.metrics.StatusCountGauges;
import com.cricketauction.player.PlayerStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Players by status ({@code cricket_players{status="available|in_bidding|sold|unsold"}}) and the points spent on
 * sold players across all auctions, read from the database.
 */
@Component
class PlayerStatsGauges {

    static final String PLAYERS = BusinessMetrics.PREFIX + "players";
    static final String SOLD_POINTS = BusinessMetrics.PREFIX + "players.sold.points";

    private final JdbcClient jdbc;

    PlayerStatsGauges(JdbcClient jdbc, Clock clock, MeterRegistry registry,
                      @Value("${app.metrics.db-refresh:30s}") Duration refresh) {
        this.jdbc = jdbc;
        StatusCountGauges.register(registry, clock, refresh, PLAYERS, "Players by status", "status",
                Arrays.stream(PlayerStatus.values()).map(Enum::name).toList(), this::countByStatus);
        CachedSnapshot<Long> points = new CachedSnapshot<>("players.sold.points", this::soldPoints, refresh, clock, 0L);
        Gauge.builder(SOLD_POINTS, points::get)
                .description("Points paid for sold players, all auctions").register(registry);
    }

    Map<String, Long> countByStatus() {
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("select status, count(*) as n from player_player group by status")
                .query(rs -> {
                    counts.put(rs.getString("status"), rs.getLong("n"));
                });
        return counts;
    }

    long soldPoints() {
        return jdbc.sql("select coalesce(sum(sold_price), 0) from player_player where status = 'SOLD'")
                .query(Long.class).single();
    }
}
