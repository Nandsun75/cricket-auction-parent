package com.cricketauction.team.internal;

import com.cricketauction.common.metrics.BusinessMetrics;
import com.cricketauction.common.metrics.StatusCountGauges;
import com.cricketauction.team.OwnerStatus;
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
 * Teams by owner invitation status ({@code cricket_teams{owner_status="pending|accepted|rejected"}}), read from the
 * database.
 */
@Component
class TeamStatsGauges {

    static final String TEAMS = BusinessMetrics.PREFIX + "teams";

    private final JdbcClient jdbc;

    TeamStatsGauges(JdbcClient jdbc, Clock clock, MeterRegistry registry,
                    @Value("${app.metrics.db-refresh:30s}") Duration refresh) {
        this.jdbc = jdbc;
        StatusCountGauges.register(registry, clock, refresh, TEAMS, "Teams by owner invitation status",
                "owner_status", Arrays.stream(OwnerStatus.values()).map(Enum::name).toList(), this::countByOwnerStatus);
    }

    Map<String, Long> countByOwnerStatus() {
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("select owner_status, count(*) as n from team_team group by owner_status")
                .query(rs -> {
                    counts.put(rs.getString("owner_status"), rs.getLong("n"));
                });
        return counts;
    }
}
