package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.team.OwnerStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class TeamStatsGaugesTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void queryRunsAndReturnsOnlyKnownOwnerStatuses() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TeamStatsGauges gauges = new TeamStatsGauges(jdbc, Clock.systemUTC(), registry, Duration.ofSeconds(30));

        assertThat(gauges.countByOwnerStatus().keySet())
                .isSubsetOf(Arrays.stream(OwnerStatus.values()).map(Enum::name).toList());
        assertThat(registry.get(TeamStatsGauges.TEAMS).gauges()).hasSize(OwnerStatus.values().length);
    }
}
