package com.cricketauction.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StatusCountGaugesTest {

    @Test
    void oneGaugePerStatusFromOneQueryWithMissingStatusesAtZero() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicInteger queries = new AtomicInteger();
        StatusCountGauges.register(registry, new CachedSnapshotTest.StepClock(Instant.EPOCH), Duration.ofSeconds(30),
                "cricket.things", "Things by status", "status", List.of("DRAFT", "LIVE", "COMPLETED"), () -> {
                    queries.incrementAndGet();
                    return Map.of("DRAFT", 3L, "LIVE", 1L);
                });

        assertThat(registry.get("cricket.things").tag("status", "draft").gauge().value()).isEqualTo(3);
        assertThat(registry.get("cricket.things").tag("status", "live").gauge().value()).isEqualTo(1);
        assertThat(registry.get("cricket.things").tag("status", "completed").gauge().value()).isZero();
        assertThat(queries).hasValue(1);
    }
}
