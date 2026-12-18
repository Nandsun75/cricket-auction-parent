package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveLotTestHelper.LIVE_STATE_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.assertLiveStateEnvelope;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardCompletedFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.viewersOf;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSseProblem;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.assertViewersEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.LiveStreamTestHelper.openStreamRaw;
import static com.cricketauction.functional.ViewerCountTestHelper.DISCONNECT_BOUND;
import static com.cricketauction.functional.ViewerCountTestHelper.ONE_TICK;
import static com.cricketauction.functional.ViewerCountTestHelper.awaitStateViewers;
import static com.cricketauction.functional.ViewerCountTestHelper.closeAll;
import static com.cricketauction.functional.ViewerCountTestHelper.settle;
import static com.cricketauction.functional.ViewerCountTestHelper.stateViewers;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-026 Live viewer count on the auction page, black box over HTTP: {@code viewers} in the live state
 * ({@code GET /auctions/{id}/live/state} and the stream's {@code snapshot}) and the {@code viewers} SSE event sent on
 * the 5 s heartbeat tick only when the count changed. Runs with the default configuration (5 s tick); waits are
 * bounded as described in {@link ViewerCountTestHelper}.
 */
@Tag("FEAT-026")
class FEAT026ViewerCountFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1, BR-2

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    @Tag("BR-4")
    void noOneConnectedLiveStateShowsZeroViewersInDraftLiveAndCompleted() {
        LiveFixture draft = standardDraftFixture();
        LiveFixture live = standardLiveFixture();
        LiveFixture completed = standardCompletedFixture();

        for (var c : List.of(Map.entry(draft, "DRAFT"), Map.entry(live, "LIVE"), Map.entry(completed, "COMPLETED"))) {
            Map<String, Object> state =
                    stateMap(getLiveState(null, c.getKey().id()).then().statusCode(200).extract().response());
            assertThat(state).containsOnlyKeys(LIVE_STATE_KEYS);
            assertLiveStateEnvelope(state, c.getValue());
            assertThat(viewersOf(state)).as("viewers on %s auction with no stream", c.getValue()).isZero();

            // Same with the auctioneer's token
            Map<String, Object> authed = stateMap(
                    getLiveState(c.getKey().token(), c.getKey().id()).then().statusCode(200).extract().response());
            assertThat(viewersOf(authed)).isZero();
        }

        // LIVE with an open lot: still 0 viewers
        putUp(live.token(), live.id()).then().statusCode(201);
        assertThat(stateViewers(live.id())).isZero();
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("EDGE")
    void pollingLiveStateIsNotCountedAsAViewer() {
        LiveFixture f = standardLiveFixture();
        for (int i = 0; i < 5; i++) {
            getLiveState(i % 2 == 0 ? null : f.token(), f.id()).then().statusCode(200);
        }
        assertThat(stateViewers(f.id())).isZero();
    }

    // ------------------------------------------------------------------ AC-2, BR-1, BR-2

    @Test
    @Tag("AC-2")
    @Tag("BR-1")
    @Tag("BR-2")
    void thirdConnectingViewerSeesThreeViewersInItsSnapshot() throws Exception {
        LiveFixture f = standardLiveFixture();
        List<SseConnection> streams = new ArrayList<>();
        try {
            // anonymous, auctioneer token, anonymous: every open stream counts
            String[] tokens = {null, f.token(), null};
            for (int i = 0; i < tokens.length; i++) {
                SseConnection s = openStream(port, f.id(), tokens[i]);
                streams.add(s);
                assertStreamOpened(s);
                Map<String, Object> snapshot = assertSnapshotEvent(s.nextEvent(), "LIVE");
                assertThat(viewersOf(snapshot)).as("snapshot viewers of stream %d", i + 1).isEqualTo(i + 1);
            }
            assertThat(stateViewers(f.id())).isEqualTo(3);
        } finally {
            closeAll(streams);
        }
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void twoTabsOfTheSameUserCountAsTwoViewers() throws Exception {
        LiveFixture f = standardLiveFixture();
        String ownerToken = f.owner(0).accessToken();
        try (SseConnection tab1 = openStream(port, f.id(), ownerToken);
                SseConnection tab2 = openStream(port, f.id(), ownerToken)) {
            assertStreamOpened(tab1);
            assertThat(viewersOf(assertSnapshotEvent(tab1.nextEvent(), "LIVE"))).isEqualTo(1);
            assertStreamOpened(tab2);
            assertThat(viewersOf(assertSnapshotEvent(tab2.nextEvent(), "LIVE"))).isEqualTo(2);
            assertThat(stateViewers(f.id())).isEqualTo(2);
        }
    }

    // ------------------------------------------------------------------ AC-3, BR-3

    @Test
    @Tag("AC-3")
    @Tag("BR-3")
    void fourthViewerConnectingSendsCountFourToAllViewersWithinOneTick() throws Exception {
        LiveFixture f = standardLiveFixture();
        List<SseConnection> streams = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                SseConnection s = openStream(port, f.id());
                streams.add(s);
                assertStreamOpened(s);
                assertSnapshotEvent(s.nextEvent(), "LIVE");
            }
            settle(streams.toArray(SseConnection[]::new));

            SseConnection fourth = openStream(port, f.id());
            streams.add(fourth);
            assertStreamOpened(fourth);
            assertThat(viewersOf(assertSnapshotEvent(fourth.nextEvent(), "LIVE"))).isEqualTo(4);

            for (int i = 0; i < streams.size(); i++) {
                assertViewersEvent(streams.get(i).nextViewersEvent(ONE_TICK), 4);
            }
            assertThat(stateViewers(f.id())).isEqualTo(4);
        } finally {
            closeAll(streams);
        }
    }

    // ------------------------------------------------------------------ AC-4, BR-3

    @Test
    @Tag("AC-4")
    @Tag("BR-3")
    void unchangedCountSendsNoViewersEventOnLaterTicksEvenWhenOtherEventsFlow() throws Exception {
        LiveFixture f = standardLiveFixture();
        try (SseConnection s1 = openStream(port, f.id());
                SseConnection s2 = openStream(port, f.id())) {
            assertStreamOpened(s1);
            assertSnapshotEvent(s1.nextEvent(), "LIVE");
            assertStreamOpened(s2);
            assertSnapshotEvent(s2.nextEvent(), "LIVE");
            settle(s1, s2);

            // A lot event during the quiet window does not change the count, so no viewers event
            putUp(f.token(), f.id()).then().statusCode(201);
            assertThat(s1.nextEvent().event()).isEqualTo("lot-opened");
            assertThat(s2.nextEvent().event()).isEqualTo("lot-opened");

            // More than two ticks pass with 2 viewers throughout
            Duration quiet = Duration.ofSeconds(11);
            s1.assertNoViewersEventFor(quiet);
            s2.assertNoViewersEventFor(Duration.ofMillis(100));
            assertThat(stateViewers(f.id())).isEqualTo(2);
        }
    }

    // ------------------------------------------------------------------ AC-5, BR-3

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void viewerDisconnectSendsLowerCountToRemainingViewers() throws Exception {
        LiveFixture f = standardLiveFixture();
        SseConnection s1 = openStream(port, f.id());
        SseConnection s2 = openStream(port, f.id());
        SseConnection s3 = openStream(port, f.id());
        try {
            for (SseConnection s : List.of(s1, s2, s3)) {
                assertStreamOpened(s);
                assertSnapshotEvent(s.nextEvent(), "LIVE");
            }
            settle(s1, s2, s3);

            long closedAt = System.nanoTime();
            s3.close();

            var lower = s1.pollViewersEvent(DISCONNECT_BOUND);
            if (lower == null) {
                throw new AssertionError("No 'viewers' event within " + DISCONNECT_BOUND + " after a viewer disconnected"
                        + " (3 ticks + 2 s); GET /live/state viewers is now " + stateViewers(f.id()));
            }
            assertViewersEvent(lower, 2);
            assertViewersEvent(s2.nextViewersEvent(Duration.ofSeconds(2)), 2);
            long elapsedMs = (System.nanoTime() - closedAt) / 1_000_000;
            assertThat(elapsedMs).as("ms from disconnect to the lower count").isLessThan(DISCONNECT_BOUND.toMillis());
            assertThat(stateViewers(f.id())).isEqualTo(2);

            // The remaining streams stay open and keep receiving live events
            putUp(f.token(), f.id()).then().statusCode(201);
            assertThat(s1.nextEvent().event()).isEqualTo("lot-opened");
            assertThat(s2.nextEvent().event()).isEqualTo("lot-opened");
        } finally {
            closeAll(List.of(s1, s2, s3));
        }
    }

    // ------------------------------------------------------------------ BR-4

    @Test
    @Tag("BR-4")
    @Tag("AC-5")
    @Tag("EDGE")
    void countReturnsToZeroAndNeverGoesNegativeWhenEveryoneLeaves() throws Exception {
        LiveFixture f = standardLiveFixture();
        // Quick open/close churn, then two streams that leave
        for (int i = 0; i < 3; i++) {
            try (SseConnection s = openStream(port, f.id())) {
                assertStreamOpened(s);
                assertSnapshotEvent(s.nextEvent(), "LIVE");
            }
        }
        SseConnection a = openStream(port, f.id());
        SseConnection b = openStream(port, f.id());
        assertStreamOpened(a);
        assertSnapshotEvent(a.nextEvent(), "LIVE");
        assertStreamOpened(b);
        assertSnapshotEvent(b.nextEvent(), "LIVE");
        a.close();
        b.close();

        awaitStateViewers(f.id(), 0, DISCONNECT_BOUND);

        // A new viewer after everyone left is counted from zero again
        try (SseConnection again = openStream(port, f.id())) {
            assertStreamOpened(again);
            assertThat(viewersOf(assertSnapshotEvent(again.nextEvent(), "LIVE"))).isEqualTo(1);
            assertThat(stateViewers(f.id())).isEqualTo(1);
        }
        awaitStateViewers(f.id(), 0, DISCONNECT_BOUND);
    }

    @Test
    @Tag("BR-4")
    @Tag("BR-3")
    void draftAuctionCountsViewersAndSendsViewersEvent() throws Exception {
        LiveFixture f = standardDraftFixture();
        try (SseConnection s1 = openStream(port, f.id())) {
            assertStreamOpened(s1);
            assertThat(viewersOf(assertSnapshotEvent(s1.nextEvent(), "DRAFT"))).isEqualTo(1);
            settle(s1);

            try (SseConnection s2 = openStream(port, f.id())) {
                assertStreamOpened(s2);
                assertThat(viewersOf(assertSnapshotEvent(s2.nextEvent(), "DRAFT"))).isEqualTo(2);
                assertViewersEvent(s1.nextViewersEvent(ONE_TICK), 2);
                assertThat(stateViewers(f.id())).isEqualTo(2);
            }
        }
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void completingTheAuctionClosesStreamsAndCountReturnsToZero() throws Exception {
        LiveFixture f = standardLiveFixture();
        try (SseConnection s1 = openStream(port, f.id());
                SseConnection s2 = openStream(port, f.id())) {
            assertStreamOpened(s1);
            assertSnapshotEvent(s1.nextEvent(), "LIVE");
            assertStreamOpened(s2);
            assertSnapshotEvent(s2.nextEvent(), "LIVE");
            assertThat(stateViewers(f.id())).isEqualTo(2);

            complete(f.token(), f.id()).then().statusCode(200);
            assertThat(s1.nextEvent().event()).isEqualTo("auction-completed");
            s1.awaitEof();
            assertThat(s2.nextEvent().event()).isEqualTo("auction-completed");
            s2.awaitEof();
        }
        awaitStateViewers(f.id(), 0, DISCONNECT_BOUND);

        // A stream on the COMPLETED auction gets a snapshot carrying viewers, then ends; the count goes back to 0
        try (SseConnection late = openStream(port, f.id())) {
            assertStreamOpened(late);
            Map<String, Object> snapshot = assertSnapshotEvent(late.nextEvent(), "COMPLETED");
            assertThat(viewersOf(snapshot)).isGreaterThanOrEqualTo(0);
            late.awaitEof();
        }
        awaitStateViewers(f.id(), 0, DISCONNECT_BOUND);
    }

    // ------------------------------------------------------------------ BR-1 edges

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void streamsOfOneAuctionAreNotCountedOnAnother() throws Exception {
        LiveFixture a = standardLiveFixture();
        LiveFixture b = standardLiveFixture();
        try (SseConnection a1 = openStream(port, a.id());
                SseConnection a2 = openStream(port, a.id())) {
            assertStreamOpened(a1);
            assertSnapshotEvent(a1.nextEvent(), "LIVE");
            assertStreamOpened(a2);
            assertSnapshotEvent(a2.nextEvent(), "LIVE");
            assertThat(stateViewers(b.id())).isZero();
            settle(a1, a2);

            try (SseConnection b1 = openStream(port, b.id())) {
                assertStreamOpened(b1);
                assertThat(viewersOf(assertSnapshotEvent(b1.nextEvent(), "LIVE"))).isEqualTo(1);
                // A's count did not change, so A's viewers receive nothing
                a1.assertNoViewersEventFor(ONE_TICK);
                a2.assertNoViewersEventFor(Duration.ofMillis(100));
                assertThat(stateViewers(a.id())).isEqualTo(2);
                assertThat(stateViewers(b.id())).isEqualTo(1);
            }
        }
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void rejectedStreamRequestsAreNotCounted() throws Exception {
        LiveFixture f = standardLiveFixture();
        try (SseConnection s1 = openStream(port, f.id())) {
            assertStreamOpened(s1);
            assertThat(viewersOf(assertSnapshotEvent(s1.nextEvent(), "LIVE"))).isEqualTo(1);
            settle(s1);

            try (SseConnection bad = openStreamRaw(port, f.id(), "Bearer abc.def.ghi", "text/event-stream", null, null)) {
                assertSseProblem(bad, 401, "UNAUTHENTICATED");
            }
            assertThat(stateViewers(f.id())).isEqualTo(1);
            s1.assertNoViewersEventFor(ONE_TICK);
        }
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void concurrentConnectsAndDisconnectsKeepAnExactCount() throws Exception {
        LiveFixture f = standardLiveFixture();
        int n = 6;
        List<SseConnection> streams = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<SseConnection>> opens = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                opens.add(() -> openStream(port, f.id()));
            }
            for (Future<SseConnection> fut : pool.invokeAll(opens)) {
                streams.add(fut.get());
            }
            for (SseConnection s : streams) {
                assertStreamOpened(s);
                int viewers = viewersOf(assertSnapshotEvent(s.nextEvent(), "LIVE"));
                assertThat(viewers).isBetween(1, n);
            }
            assertThat(stateViewers(f.id())).isEqualTo(n);

            List<Callable<Void>> closes = new ArrayList<>();
            for (SseConnection s : streams) {
                closes.add(() -> {
                    s.close();
                    return null;
                });
            }
            for (Future<Void> fut : pool.invokeAll(closes)) {
                fut.get();
            }
        } finally {
            closeAll(streams);
        }
        awaitStateViewers(f.id(), 0, DISCONNECT_BOUND);
    }
}
