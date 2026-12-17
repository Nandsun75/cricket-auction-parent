package com.cricketauction.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CachedSnapshotTest {

    private final StepClock clock = new StepClock(Instant.parse("2026-12-17T10:00:00Z"));
    private final AtomicInteger reads = new AtomicInteger();

    @Test
    void readsOnceAndAgainOnlyAfterMaxAge() {
        CachedSnapshot<Integer> snapshot =
                new CachedSnapshot<>("test", reads::incrementAndGet, Duration.ofSeconds(30), clock, 0);

        assertThat(snapshot.get()).isEqualTo(1);
        clock.advance(Duration.ofSeconds(29));
        assertThat(snapshot.get()).isEqualTo(1);
        clock.advance(Duration.ofSeconds(1));
        assertThat(snapshot.get()).isEqualTo(2);
        assertThat(reads).hasValue(2);
    }

    @Test
    void aFailedReadKeepsTheLastValueAndWaitsForTheNextRefresh() {
        AtomicInteger calls = new AtomicInteger();
        CachedSnapshot<Integer> snapshot = new CachedSnapshot<>("test", () -> {
            if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("database down");
            }
            return calls.get() * 10;
        }, Duration.ofSeconds(30), clock, -1);

        assertThat(snapshot.get()).isEqualTo(10);
        clock.advance(Duration.ofSeconds(30));
        assertThat(snapshot.get()).isEqualTo(10);
        assertThat(snapshot.get()).isEqualTo(10);
        assertThat(calls).hasValue(2);
        clock.advance(Duration.ofSeconds(30));
        assertThat(snapshot.get()).isEqualTo(30);
    }

    @Test
    void aFirstReadThatFailsGivesTheInitialValue() {
        CachedSnapshot<Integer> snapshot = new CachedSnapshot<>("test", () -> {
            throw new IllegalStateException("database down");
        }, Duration.ofSeconds(30), clock, 7);

        assertThat(snapshot.get()).isEqualTo(7);
    }

    static final class StepClock extends Clock {

        private Instant now;

        StepClock(Instant start) {
            this.now = start;
        }

        void advance(Duration step) {
            now = now.plus(step);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
