package com.cricketauction.common.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Registers one gauge per known status ({@code cricket_auctions{status="live"}}, ...) from a single
 * {@code select status, count(*) ... group by status} query, re-run at most once per {@code refresh}. A status
 * with no rows reads 0, so every series exists from the first scrape.
 */
public final class StatusCountGauges {

    private StatusCountGauges() {
    }

    /**
     * @param counts   count per status value as stored in the table (for example {@code LIVE}); missing means 0
     * @param statuses every status the table allows, as stored; the tag value is the lower-case form
     */
    public static void register(MeterRegistry registry, Clock clock, Duration refresh, String name,
                                String description, String tagKey, List<String> statuses,
                                Supplier<Map<String, Long>> counts) {
        CachedSnapshot<Map<String, Long>> snapshot = new CachedSnapshot<>(name, counts, refresh, clock, Map.of());
        for (String status : statuses) {
            Gauge.builder(name, () -> snapshot.get().getOrDefault(status, 0L))
                    .description(description)
                    .tag(tagKey, status.toLowerCase(Locale.ROOT))
                    .register(registry);
        }
    }
}
