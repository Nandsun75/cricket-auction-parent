package com.cricketauction.functional;

import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.viewersOf;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSseProblem;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.ViewerCountTestHelper.DISCONNECT_BOUND;
import static com.cricketauction.functional.ViewerCountTestHelper.awaitStateViewers;
import static com.cricketauction.functional.ViewerCountTestHelper.stateViewers;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * FEAT-026 BR-1 edge: a stream refused with 503 {@code LIVE_CONNECTIONS_FULL} (FEAT-018 BR-6) is not an open
 * stream, so it is not counted. Same properties as {@code FEAT018ConnectionLimitFT}, so the Spring context is shared.
 */
@Tag("FEAT-026")
@TestPropertySource(
        properties = {"app.bidding.sse.max-connections-per-auction=2", "app.bidding.sse.heartbeat-interval=1s"})
class FEAT026ConnectionLimitFT extends FunctionalTestBase {

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void streamRefusedBecauseTheAuctionIsFullIsNotCounted() throws Exception {
        LiveFixture f = standardLiveFixture();
        try (SseConnection s1 = openStream(port, f.id())) {
            assertStreamOpened(s1);
            assertThat(viewersOf(assertSnapshotEvent(s1.nextEvent(), "LIVE"))).isEqualTo(1);
            try (SseConnection s2 = openStream(port, f.id())) {
                assertStreamOpened(s2);
                assertThat(viewersOf(assertSnapshotEvent(s2.nextEvent(), "LIVE"))).isEqualTo(2);

                try (SseConnection refused = openStream(port, f.id())) {
                    assertSseProblem(refused, 503, "LIVE_CONNECTIONS_FULL");
                }
                assertThat(stateViewers(f.id())).isEqualTo(2);
            }
            awaitStateViewers(f.id(), 1, DISCONNECT_BOUND);
        }
        awaitStateViewers(f.id(), 0, DISCONNECT_BOUND);
    }
}
