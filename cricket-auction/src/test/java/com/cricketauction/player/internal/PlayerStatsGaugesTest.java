package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.player.PlayerStatus;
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
class PlayerStatsGaugesTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void queriesRunAndReturnOnlyKnownStatuses() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PlayerStatsGauges gauges = new PlayerStatsGauges(jdbc, Clock.systemUTC(), registry, Duration.ofSeconds(30));

        assertThat(gauges.countByStatus().keySet())
                .isSubsetOf(Arrays.stream(PlayerStatus.values()).map(Enum::name).toList());
        assertThat(gauges.soldPoints()).isNotNegative();
        assertThat(registry.get(PlayerStatsGauges.PLAYERS).gauges()).hasSize(PlayerStatus.values().length);
    }
}
