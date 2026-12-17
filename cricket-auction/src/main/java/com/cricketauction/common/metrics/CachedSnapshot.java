package com.cricketauction.common.metrics;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A value read from the database for a Prometheus gauge, re-read at most once per {@code maxAge}. Prometheus scrapes
 * every 15 seconds and a dashboard may show several gauges from one query, so the query runs once per refresh, not once
 * per gauge per scrape. A failed read keeps the last good value (or {@code initial}) and never fails the scrape.
 */
public final class CachedSnapshot<T> implements Supplier<T> {

    private static final Logger log = LoggerFactory.getLogger(CachedSnapshot.class);

    private final String name;
    private final Supplier<T> loader;
    private final Duration maxAge;
    private final Clock clock;
    private T value;
    private Instant loadedAt;

    public CachedSnapshot(String name, Supplier<T> loader, Duration maxAge, Clock clock, T initial) {
        this.name = Objects.requireNonNull(name);
        this.loader = Objects.requireNonNull(loader);
        this.maxAge = Objects.requireNonNull(maxAge);
        this.clock = Objects.requireNonNull(clock);
        this.value = Objects.requireNonNull(initial);
    }

    @Override
    public synchronized T get() {
        Instant now = clock.instant();
        if (loadedAt == null || !now.isBefore(loadedAt.plus(maxAge))) {
            try {
                value = Objects.requireNonNull(loader.get());
            } catch (RuntimeException e) {
                log.warn("metrics snapshot {} could not be refreshed: {}", name, e.getClass().getSimpleName());
            }
            // a failed read is not retried on every scrape: the database may be down or slow
            loadedAt = now;
        }
        return value;
    }
}
