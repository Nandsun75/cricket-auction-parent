package com.cricketauction.bidding.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the SSE live updates stream (FEAT-018 BR-5, BR-6).
 * The stream tick (heartbeat comment, then the FEAT-026 viewer count) runs every 5 s, or at the heartbeat interval
 * when that is shorter.
 */
@ConfigurationProperties("app.bidding.sse")
record LiveSseProperties(
        Duration heartbeatInterval,
        int maxConnectionsPerAuction,
        int maxConnectionsPerInstance) {

    static final Duration DEFAULT_HEARTBEAT_INTERVAL = Duration.ofSeconds(15);
    static final int DEFAULT_MAX_CONNECTIONS_PER_AUCTION = 1000;
    static final int DEFAULT_MAX_CONNECTIONS_PER_INSTANCE = 5000;
    static final Duration MAX_VIEWERS_INTERVAL = Duration.ofSeconds(5);

    LiveSseProperties {
        if (heartbeatInterval == null || heartbeatInterval.isNegative() || heartbeatInterval.isZero()) {
            heartbeatInterval = DEFAULT_HEARTBEAT_INTERVAL;
        }
        if (maxConnectionsPerAuction <= 0) {
            maxConnectionsPerAuction = DEFAULT_MAX_CONNECTIONS_PER_AUCTION;
        }
        if (maxConnectionsPerInstance <= 0) {
            maxConnectionsPerInstance = DEFAULT_MAX_CONNECTIONS_PER_INSTANCE;
        }
    }

    /** Interval of the stream tick: the heartbeat interval, capped at 5 s (FEAT-026 BR-3). */
    Duration viewersInterval() {
        return heartbeatInterval.compareTo(MAX_VIEWERS_INTERVAL) < 0 ? heartbeatInterval : MAX_VIEWERS_INTERVAL;
    }
}
