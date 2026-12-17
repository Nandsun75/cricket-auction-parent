package com.cricketauction.functional;

import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSseProblem;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.LiveStreamTestHelper.openStreamRaw;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * FEAT-018 AC-9 (and BR-6): with {@code app.bidding.sse.max-connections-per-auction=2}, a third stream on the
 * same auction returns 503 {@code LIVE_CONNECTIONS_FULL} as {@code application/problem+json} (even with
 * {@code Accept: text/event-stream}), while another auction and the polling fallback {@code GET .../live/state}
 * still succeed; closing one stream frees a slot so a new stream returns 200 {@code text/event-stream}.
 */
@Tag("FEAT-018")
@TestPropertySource(
        properties = {"app.bidding.sse.max-connections-per-auction=2", "app.bidding.sse.heartbeat-interval=1s"})
class FEAT018ConnectionLimitFT extends FunctionalTestBase {

    @Test
    @Tag("AC-9")
    @Tag("BR-6")
    void thirdStreamOnSameAuctionReturns503ProblemJsonAndSlotFreesAfterClosingOne() throws Exception {
        LiveFixture a1 = standardLiveFixture();
        LiveFixture a2 = standardLiveFixture();

        SseConnection s1 = openStream(port, a1.id());
        SseConnection s2 = openStream(port, a1.id());
        SseConnection s4 = null;
        try {
            assertStreamOpened(s1);
            assertSnapshotEvent(s1.nextEvent(), "LIVE");
            assertStreamOpened(s2);
            assertSnapshotEvent(s2.nextEvent(), "LIVE");

            // 3rd stream on same auction -> 503 LIVE_CONNECTIONS_FULL as application/problem+json (even with Accept: text/event-stream)
            String reqId = "ft-feat018-503-full";
            try (SseConnection s3 = openStreamRaw(port, a1.id(), null, "text/event-stream", reqId, null)) {
                assertSseProblem(s3, 503, "LIVE_CONNECTIONS_FULL", reqId);
            }

            // Authenticated 3rd stream on same auction is also rejected with 503
            try (SseConnection s3Auth = openStream(port, a1.id(), a1.token())) {
                assertSseProblem(s3Auth, 503, "LIVE_CONNECTIONS_FULL");
            }

            // BR-6 polling fallback: GET /live/state still returns 200 while SSE slots are full
            Map<String, Object> polled =
                    stateMap(getLiveState(null, a1.id()).then().statusCode(200).extract().response());
            assertNoOpenLotState(polled, "LIVE", a1, 7, 0, 0, 0);

            // Different auction A2 is NOT blocked by A1's per-auction cap
            try (SseConnection otherAuction = openStream(port, a2.id())) {
                assertStreamOpened(otherAuction);
                assertSnapshotEvent(otherAuction.nextEvent(), "LIVE");
            }

            // Close S1; wait for disconnect/heartbeat cleanup so slot frees (up to 6 s with 1 s heartbeat)
            s1.close();
            s1 = null;

            long deadline = System.nanoTime() + Duration.ofSeconds(6).toNanos();
            while (System.nanoTime() < deadline) {
                SseConnection attempt = openStream(port, a1.id());
                if (attempt.statusCode() == 200) {
                    s4 = attempt;
                    break;
                }
                assertSseProblem(attempt, 503, "LIVE_CONNECTIONS_FULL");
                attempt.close();
                sleepMillis(250);
            }

            assertThat(s4)
                    .as("new stream on auction %s should succeed with 200 once one of the 2 streams closed", a1.id())
                    .isNotNull();
            assertStreamOpened(s4);
            Map<String, Object> snap4 = assertSnapshotEvent(s4.nextEvent(), "LIVE");
            assertNoOpenLotState(snap4, "LIVE", a1, 7, 0, 0, 0);

            // With S2 + S4 both open (2 active again), a new stream returns 503 LIVE_CONNECTIONS_FULL
            try (SseConnection s5 = openStream(port, a1.id())) {
                assertSseProblem(s5, 503, "LIVE_CONNECTIONS_FULL");
            }
        } finally {
            if (s1 != null) {
                s1.close();
            }
            s2.close();
            if (s4 != null) {
                s4.close();
            }
        }
    }
}
