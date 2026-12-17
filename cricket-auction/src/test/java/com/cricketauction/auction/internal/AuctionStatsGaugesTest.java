package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, AuctionRepository.class})
class AuctionStatsGaugesTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Autowired
    AuctionRepository repo;

    @Autowired
    JdbcClient jdbc;

    @Test
    void countsAuctionsByStatus() {
        AuctionStatsGauges gauges = new AuctionStatsGauges(jdbc, Clock.fixed(NOW, ZoneOffset.UTC),
                new SimpleMeterRegistry(), Duration.ofSeconds(30));
        Map<String, Long> before = gauges.countByStatus();

        repo.insert(901L, "StatDraft001", sample("Draft one"), NOW);
        repo.insert(901L, "StatDraft002", sample("Draft two"), NOW);
        long live = repo.insert(902L, "StatLive0001", sample("Live"), NOW);
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :at WHERE id = :id")
                .param("at", Timestamp.from(NOW))
                .param("id", live)
                .update();

        Map<String, Long> after = gauges.countByStatus();
        assertThat(after.getOrDefault("DRAFT", 0L) - before.getOrDefault("DRAFT", 0L)).isEqualTo(2);
        assertThat(after.getOrDefault("LIVE", 0L) - before.getOrDefault("LIVE", 0L)).isEqualTo(1);
        assertThat(after.getOrDefault("COMPLETED", 0L)).isEqualTo(before.getOrDefault("COMPLETED", 0L));
    }

    private static AuctionValidator.ValidAuction sample(String name) {
        return new AuctionValidator.ValidAuction(name, NOW.plusSeconds(3600), 100_000L, 11, 15, 1_000L, 500L,
                List.of());
    }
}
