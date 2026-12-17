package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class LiveSseHubTest {

    @Test
    void defaultsHeartbeatTo15sAndLimitsTo1000PerAuctionAnd5000PerInstance() {
        LiveSseProperties props = new LiveSseProperties(null, 0, 0);
        assertThat(props.heartbeatInterval()).isEqualTo(Duration.ofSeconds(15));
        assertThat(props.maxConnectionsPerAuction()).isEqualTo(1000);
        assertThat(props.maxConnectionsPerInstance()).isEqualTo(5000);
    }

    @Test
    void enforcesPerAuctionAndPerInstanceLimitsAndReleasesIdempotently() {
        LiveSseHub hub = new LiveSseHub(new LiveSseProperties(Duration.ofSeconds(15), 2, 3));
        try {
            LiveSseHub.SseSession a1 = hub.acquireSession(10L);
            LiveSseHub.SseSession a2 = hub.acquireSession(10L);

            assertThatThrownBy(() -> hub.acquireSession(10L))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                        assertThat(api.errorCode()).isEqualTo("LIVE_CONNECTIONS_FULL");
                    });
            assertThat(hub.totalConnections()).isEqualTo(2);
            assertThat(hub.auctionConnections(10L)).isEqualTo(2);

            assertThat(hub.watchedAuctions()).isEqualTo(1);

            LiveSseHub.SseSession b1 = hub.acquireSession(20L);
            assertThat(hub.totalConnections()).isEqualTo(3);
            assertThat(hub.watchedAuctions()).isEqualTo(2);

            assertThatThrownBy(() -> hub.acquireSession(30L))
                    .isInstanceOf(ApiException.class)
                    .extracting("errorCode")
                    .isEqualTo("LIVE_CONNECTIONS_FULL");

            // Idempotent double release decrements once.
            a1.releaseSlot();
            a1.releaseSlot();
            assertThat(hub.totalConnections()).isEqualTo(2);
            assertThat(hub.auctionConnections(10L)).isEqualTo(1);

            LiveSseHub.SseSession c1 = hub.acquireSession(30L);
            assertThat(hub.totalConnections()).isEqualTo(3);

            a2.releaseSlot();
            b1.releaseSlot();
            c1.releaseSlot();
            assertThat(hub.totalConnections()).isZero();
            assertThat(hub.watchedAuctions()).isZero();
        } finally {
            hub.destroy();
        }
    }
}
