package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAcceptedEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAlreadyLeadingEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidEntry;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertPurseMap;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertSoldResponse;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertTeamLiveState;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.currentPriceOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.leadingTeamIdOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.purseOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.saleOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_BUDGET;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MAX_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotAuctionBody;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.withoutViewers;
import static com.cricketauction.functional.LiveLotTestHelper.teamsOf;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.LiveStreamTestHelper.assertAuctionCompletedEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertBidEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertLotOpenedEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertNoFullPhonesInRaw;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSoldEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.assertUnsoldEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.LiveStreamTestHelper.openStreamRaw;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import com.cricketauction.functional.LiveStreamTestHelper.SseEvent;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-018 AC-1..AC-7, AC-10 (and BR-2, BR-3, BR-4, BR-7): SSE live stream snapshot, live event ordering and
 * schema parity with HTTP responses, concurrent clients, mid-lot join snapshot, auction completion and EOF,
 * DRAFT-to-LIVE streaming, {@code /live/state} parity across all statuses, and multi-auction isolation.
 */
@Tag("FEAT-018")
class FEAT018LiveStreamFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1: snapshot first on LIVE auction

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("BR-2")
    void liveAuctionWithNoLotSendsSnapshotFirstAndKeepsStreamOpen() throws Exception {
        LiveFixture f = standardDraftFixture();
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(f.token(), f.id(), f.team(0), logo, "t1.png", "image/png").then().statusCode(200);
        String expectedT1Logo = "/api/v1/auctions/" + f.id() + "/teams/" + f.team(0) + "/logo";
        start(f.token(), f.id()).then().statusCode(200);

        String reqId = "ft-feat018-ac1-snap";
        try (SseConnection stream = openStreamRaw(port, f.id(), null, "text/event-stream", reqId, null)) {
            assertStreamOpened(stream);
            assertThat(stream.header("X-Request-Id")).contains(reqId);

            SseEvent first = stream.nextEvent();
            assertNoFullPhonesInRaw(first.data(), f);
            assertThat(first.data()).doesNotContain("phoneMasked");

            Map<String, Object> snapshot = assertSnapshotEvent(first, "LIVE");
            assertNoOpenLotState(snapshot, "LIVE", f, 7, 0, 0, 0);
            assertThat(teamsOf(snapshot).get(0).get("logoUrl")).isEqualTo(expectedT1Logo);
            assertThat(teamsOf(snapshot).get(1).get("logoUrl")).isNull();

            // Stream stays open (no unexpected EOF or spurious events)
            stream.assertNoEventFor(Duration.ofMillis(400));
        }

        // Also opens cleanly when Accept header is omitted
        try (SseConnection noAccept = openStreamRaw(port, f.id(), null, null, null, null)) {
            assertStreamOpened(noAccept);
            Map<String, Object> snapshot = assertSnapshotEvent(noAccept.nextEvent(), "LIVE");
            assertNoOpenLotState(snapshot, "LIVE", f, 7, 0, 0, 0);
        }
    }

    // ------------------------------------------------------------------ AC-2: lot-opened, bid, bid, sold

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    @SuppressWarnings("unchecked")
    void putUpTwoBidsAndSoldEmitConsecutiveEventsMatchingHttpResponses() throws Exception {
        LiveFixture f = standardLiveFixture();

        try (SseConnection stream = openStream(port, f.id())) {
            assertStreamOpened(stream);
            Map<String, Object> snapshot = assertSnapshotEvent(stream.nextEvent(), "LIVE");
            long seq0 = seqOf(snapshot);

            // 1. Put up -> lot-opened (seq0 + 1)
            Response putUpRes = putUp(f.token(), f.id());
            putUpRes.then().statusCode(201);
            Map<String, Object> openedHttp = stateMap(putUpRes);
            String lotId = lotIdOf(openedHttp);
            long playerId = lotPlayerIdOf(openedHttp);

            SseEvent lotOpenedEv = stream.nextEvent();
            assertNoFullPhonesInRaw(lotOpenedEv.data(), f);
            Map<String, Object> lotOpenedData = assertLotOpenedEvent(lotOpenedEv, seq0 + 1);
            assertThat(seqOf(openedHttp)).isEqualTo(seq0 + 1);
            assertThat(lotOf(lotOpenedData)).isEqualTo(lotOf(openedHttp));
            assertThat(teamsOf(lotOpenedData)).isEqualTo(teamsOf(openedHttp));
            assertTeamLiveState(lotOpenedData, f.team(0), 15_000L, 0, 4, 13_000L, true);
            assertTeamLiveState(lotOpenedData, f.team(1), 15_000L, 0, 4, 13_000L, true);
            assertCounts(lotOpenedData, 6, 1, 0, 0);

            // 2. O1 bids 1,000 -> bid (seq0 + 2)
            Map<String, Object> bid1Http =
                    assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L));
            SseEvent bid1Ev = stream.nextEvent();
            assertNoFullPhonesInRaw(bid1Ev.data(), f);
            Map<String, Object> bid1Data = assertBidEvent(bid1Ev, seq0 + 2);
            assertThat(seqOf(bid1Http)).isEqualTo(seq0 + 2);
            assertBidEntry((Map<String, Object>) bid1Data.get("bid"), 1, f.team(0), 1_000L);
            assertThat(lotOf(bid1Data)).isEqualTo(lotOf(bid1Http));
            assertThat(teamsOf(bid1Data)).isEqualTo(teamsOf(bid1Http));
            assertTeamLiveState(bid1Data, f.team(0), 15_000L, 0, 4, 13_000L, true);
            assertTeamLiveState(bid1Data, f.team(1), 15_000L, 0, 4, 13_000L, true);
            assertCounts(bid1Data, 6, 1, 0, 0);

            // Rejected bid & ALREADY_LEADING no-op must NOT emit SSE bid events
            assertProblem(bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 1_234L), 400, "INVALID_BID_AMOUNT");
            assertBidAlreadyLeadingEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 1L, 1_500L));
            stream.assertNoEventFor(Duration.ofMillis(300));

            // 3. O2 bids 2,000 -> bid (seq0 + 3)
            Map<String, Object> bid2Http =
                    assertBidAcceptedEnvelope(bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 2_000L));
            SseEvent bid2Ev = stream.nextEvent();
            Map<String, Object> bid2Data = assertBidEvent(bid2Ev, seq0 + 3);
            assertThat(seqOf(bid2Http)).isEqualTo(seq0 + 3);
            assertBidEntry((Map<String, Object>) bid2Data.get("bid"), 2, f.team(1), 2_000L);
            assertThat(lotOf(bid2Data)).isEqualTo(lotOf(bid2Http));
            assertThat(teamsOf(bid2Data)).isEqualTo(teamsOf(bid2Http));
            assertTeamLiveState(bid2Data, f.team(0), 15_000L, 0, 4, 13_000L, true);
            assertTeamLiveState(bid2Data, f.team(1), 15_000L, 0, 4, 13_000L, true);
            assertCounts(bid2Data, 6, 1, 0, 0);

            // 4. A marks Sold -> sold (seq0 + 4)
            Response soldRes = sold(f.token(), f.id(), lotId, 2L);
            assertSoldResponse(soldRes, playerId, f.team(1), 2_000L, 2, 15_000L, 2_000L, 13_000L, 1, 4);
            SseEvent soldEv = stream.nextEvent();
            assertNoFullPhonesInRaw(soldEv.data(), f);
            Map<String, Object> soldData = assertSoldEvent(soldEv, seq0 + 4);
            assertThat((Map<String, Object>) soldData.get("sale")).isEqualTo(saleOf(soldRes));
            assertThat((Map<String, Object>) soldData.get("purse")).isEqualTo(purseOf(soldRes));
            assertPurseMap((Map<String, Object>) soldData.get("purse"), 15_000L, 2_000L, 13_000L, 1, 4);
            assertTeamLiveState(soldData, f.team(0), 15_000L, 0, 4, null, null);
            assertTeamLiveState(soldData, f.team(1), 13_000L, 1, 4, null, null);
            assertCounts(soldData, 6, 0, 1, 0);

            // Safe retry of POST /sold must NOT emit a duplicate sold event
            sold(f.token(), f.id(), lotId, 2L).then().statusCode(200);
            stream.assertNoEventFor(Duration.ofMillis(300));
        }
    }

    // ------------------------------------------------------------------ AC-3: lot-opened, unsold

    @Test
    @Tag("AC-3")
    @Tag("BR-3")
    void putUpAndUnsoldEmitLotOpenedAndUnsoldWithNullBidFlags() throws Exception {
        LiveFixture f = standardLiveFixture();

        try (SseConnection stream = openStream(port, f.id())) {
            assertStreamOpened(stream);
            long seq0 = seqOf(assertSnapshotEvent(stream.nextEvent(), "LIVE"));

            Map<String, Object> openedHttp =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(openedHttp);
            long playerId = lotPlayerIdOf(openedHttp);

            Map<String, Object> lotOpenedData = assertLotOpenedEvent(stream.nextEvent(), seq0 + 1);
            assertThat(lotOf(lotOpenedData)).isEqualTo(lotOf(openedHttp));

            unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
            SseEvent unsoldEv = stream.nextEvent();
            assertNoFullPhonesInRaw(unsoldEv.data(), f);
            Map<String, Object> unsoldData = assertUnsoldEvent(unsoldEv, seq0 + 2, playerId, 6, 0, 0, 1);
            assertTeamLiveState(unsoldData, f.team(0), 15_000L, 0, 4, null, null);
            assertTeamLiveState(unsoldData, f.team(1), 15_000L, 0, 4, null, null);
        }
    }

    // ------------------------------------------------------------------ AC-4: multiple concurrent streams

    @Test
    @Tag("AC-4")
    @Tag("BR-1")
    @Tag("BR-3")
    void multipleConcurrentStreamsAnonymousAndAuthenticatedReceiveIdenticalEventsAndSeq() throws Exception {
        LiveFixture f = standardLiveFixture();

        try (SseConnection anon = openStream(port, f.id());
                SseConnection o1Stream = openStream(port, f.id(), f.owner(0).accessToken());
                SseConnection aStream = openStream(port, f.id(), f.token())) {
            assertStreamOpened(anon);
            assertStreamOpened(o1Stream);
            assertStreamOpened(aStream);

            SseEvent snapAnon = anon.nextEvent();
            SseEvent snapO1 = o1Stream.nextEvent();
            SseEvent snapA = aStream.nextEvent();
            long seq0 = seqOf(assertSnapshotEvent(snapAnon, "LIVE"));
            assertThat(snapO1.id()).isEqualTo(snapAnon.id());
            assertThat(snapO1.event()).isEqualTo(snapAnon.event());
            assertThat(withoutViewers(snapO1.json())).isEqualTo(withoutViewers(snapAnon.json()));
            assertThat(snapA.id()).isEqualTo(snapAnon.id());
            assertThat(withoutViewers(snapA.json())).isEqualTo(withoutViewers(snapAnon.json()));

            // Put up -> O1 bid -> O2 bid -> Sold
            Map<String, Object> opened =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(opened);
            bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
            bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 1_500L).then().statusCode(200);
            sold(f.token(), f.id(), lotId, 2L).then().statusCode(200);

            List<String> expectedNames = List.of("lot-opened", "bid", "bid", "sold");
            for (int i = 0; i < expectedNames.size(); i++) {
                long expectedSeq = seq0 + i + 1;
                String expectedName = expectedNames.get(i);

                SseEvent eAnon = anon.nextEvent();
                SseEvent eO1 = o1Stream.nextEvent();
                SseEvent eA = aStream.nextEvent();

                assertThat(eAnon.event()).isEqualTo(expectedName);
                assertThat(eAnon.id()).isEqualTo(String.valueOf(expectedSeq));
                assertThat(eO1.event()).isEqualTo(expectedName);
                assertThat(eO1.id()).isEqualTo(eAnon.id());
                assertThat(eO1.json()).isEqualTo(eAnon.json());
                assertThat(eA.event()).isEqualTo(expectedName);
                assertThat(eA.id()).isEqualTo(eAnon.id());
                assertThat(eA.json()).isEqualTo(eAnon.json());
            }
        }
    }

    // ------------------------------------------------------------------ AC-5: snapshot mid-lot + BR-4 no replay

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    @Tag("BR-4")
    void lateJoiningStreamMidLotGetsSnapshotWithCurrentBidsAndMatchingSeqAndContinuesReceivingEvents()
            throws Exception {
        LiveFixture f = standardLiveFixture();

        try (SseConnection existing = openStream(port, f.id())) {
            assertStreamOpened(existing);
            long seq0 = seqOf(assertSnapshotEvent(existing.nextEvent(), "LIVE"));

            Map<String, Object> opened =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(opened);
            bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
            bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 2_000L).then().statusCode(200);

            assertLotOpenedEvent(existing.nextEvent(), seq0 + 1);
            assertBidEvent(existing.nextEvent(), seq0 + 2);
            Map<String, Object> lastBidEvent = assertBidEvent(existing.nextEvent(), seq0 + 3);
            long lastSeq = seq0 + 3;

            // Open late-joining stream mid-lot, and another sending Last-Event-ID (BR-4: snapshot, no replay)
            try (SseConnection late = openStream(port, f.id());
                    SseConnection withLastEventId =
                            openStreamRaw(port, f.id(), null, "text/event-stream", null, String.valueOf(seq0))) {
                assertStreamOpened(late);
                assertStreamOpened(withLastEventId);

                Map<String, Object> lateSnap = assertSnapshotEvent(late.nextEvent(), "LIVE");
                assertThat(seqOf(lateSnap)).isEqualTo(lastSeq);
                assertThat(lotOf(lateSnap)).isEqualTo(lotOf(lastBidEvent));
                assertThat(bidsOf(lateSnap)).hasSize(2);
                assertBidEntry(bidsOf(lateSnap).get(0), 1, f.team(0), 1_000L);
                assertBidEntry(bidsOf(lateSnap).get(1), 2, f.team(1), 2_000L);
                assertThat(currentPriceOf(lateSnap)).isEqualTo(2_000L);
                assertThat(leadingTeamIdOf(lateSnap)).isEqualTo(f.team(1));
                assertCounts(lateSnap, 6, 1, 0, 0);

                // BR-4: Last-Event-ID client also receives a fresh snapshot at lastSeq (not replayed events)
                Map<String, Object> reconnectSnap = assertSnapshotEvent(withLastEventId.nextEvent(), "LIVE");
                assertThat(withoutViewers(reconnectSnap)).isEqualTo(withoutViewers(lateSnap));

                // Next event (sold) arrives on all three streams with seq = lastSeq + 1
                sold(f.token(), f.id(), lotId, 2L).then().statusCode(200);
                Map<String, Object> soldExisting = assertSoldEvent(existing.nextEvent(), lastSeq + 1);
                Map<String, Object> soldLate = assertSoldEvent(late.nextEvent(), lastSeq + 1);
                Map<String, Object> soldReconnect = assertSoldEvent(withLastEventId.nextEvent(), lastSeq + 1);
                assertThat(soldLate).isEqualTo(soldExisting);
                assertThat(soldReconnect).isEqualTo(soldExisting);
            }
        }
    }

    // ------------------------------------------------------------------ AC-6: completed auction

    @Test
    @Tag("AC-6")
    @Tag("BR-2")
    @Tag("BR-3")
    void completingAuctionEmitsAuctionCompletedAndClosesStreamAndNewStreamOnCompletedGetsSnapshotAndCloses()
            throws Exception {
        LiveFixture f = standardLiveFixture();

        try (SseConnection stream = openStream(port, f.id())) {
            assertStreamOpened(stream);
            long seq0 = seqOf(assertSnapshotEvent(stream.nextEvent(), "LIVE"));

            // Sell 1 player so COMPLETED counts & purses are non-trivial (sold=1, unsold=6, T2 remaining=13000)
            Map<String, Object> opened =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(opened);
            bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
            bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 2_000L).then().statusCode(200);
            sold(f.token(), f.id(), lotId, 2L).then().statusCode(200);

            assertLotOpenedEvent(stream.nextEvent(), seq0 + 1);
            assertBidEvent(stream.nextEvent(), seq0 + 2);
            assertBidEvent(stream.nextEvent(), seq0 + 3);
            assertSoldEvent(stream.nextEvent(), seq0 + 4);
            long seqBeforeComplete = seq0 + 4;

            // Complete auction -> open stream receives auction-completed and then EOF
            Response completedRes = complete(f.token(), f.id());
            completedRes.then().statusCode(200);
            String completedAtHttp = completedRes.path("timing.completedAt");

            SseEvent completedEv = stream.nextEvent();
            assertNoFullPhonesInRaw(completedEv.data(), f);
            assertAuctionCompletedEvent(completedEv, seqBeforeComplete + 1, completedAtHttp, 0, 0, 1, 6);
            stream.awaitEof();
        }

        // New anonymous stream on COMPLETED auction receives snapshot and closes cleanly (EOF)
        Map<String, Object> httpCompletedState =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        try (SseConnection afterComplete = openStream(port, f.id())) {
            assertStreamOpened(afterComplete);
            SseEvent snapEv = afterComplete.nextEvent();
            assertNoFullPhonesInRaw(snapEv.data(), f);
            Map<String, Object> snap = assertSnapshotEvent(snapEv, "COMPLETED");
            assertThat(snap.get("lot")).isNull();
            assertTeamLiveState(snap, f.team(0), 15_000L, 0, 4, null, null);
            assertTeamLiveState(snap, f.team(1), 13_000L, 1, 4, null, null);
            assertCounts(snap, 0, 0, 1, 6);
            assertThat(withoutViewers(snap)).isEqualTo(withoutViewers(httpCompletedState));
            afterComplete.awaitEof();
        }

        // New authenticated stream on COMPLETED auction also receives snapshot and closes cleanly (EOF)
        try (SseConnection authedAfterComplete = openStream(port, f.id(), f.owner(0).accessToken())) {
            assertStreamOpened(authedAfterComplete);
            Map<String, Object> snap = assertSnapshotEvent(authedAfterComplete.nextEvent(), "COMPLETED");
            assertThat(withoutViewers(snap)).isEqualTo(withoutViewers(httpCompletedState));
            authedAfterComplete.awaitEof();
        }
    }

    // ------------------------------------------------------------------ AC-7: DRAFT stream -> Start -> put up

    @Test
    @Tag("AC-7")
    @Tag("BR-2")
    void draftStreamReceivesDraftSnapshotAndReceivesLotOpenedAfterStartAndPutUp() throws Exception {
        LiveFixture f = standardDraftFixture();

        try (SseConnection stream = openStream(port, f.id())) {
            assertStreamOpened(stream);
            SseEvent snapEv = stream.nextEvent();
            assertNoFullPhonesInRaw(snapEv.data(), f);
            Map<String, Object> snap = assertSnapshotEvent(snapEv, "DRAFT");
            assertThat(snapEv.id()).isEqualTo("0");
            assertThat(seqOf(snap)).isEqualTo(0L);
            assertNoOpenLotState(snap, "DRAFT", f, 7, 0, 0, 0);

            // Stays open with no lot events while DRAFT
            stream.assertNoEventFor(Duration.ofMillis(300));

            // Start auction and put up a player -> already-open stream receives lot-opened
            start(f.token(), f.id()).then().statusCode(200);
            Map<String, Object> openedHttp =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            long openedSeq = seqOf(openedHttp);
            assertThat(openedSeq).isGreaterThanOrEqualTo(1L);

            SseEvent lotOpenedEv = stream.nextEvent();
            Map<String, Object> lotOpenedData = assertLotOpenedEvent(lotOpenedEv, openedSeq);
            assertThat(lotOf(lotOpenedData)).isEqualTo(lotOf(openedHttp));
            assertThat(teamsOf(lotOpenedData)).isEqualTo(teamsOf(openedHttp));
            assertTeamLiveState(lotOpenedData, f.team(0), 15_000L, 0, 4, 13_000L, true);
            assertTeamLiveState(lotOpenedData, f.team(1), 15_000L, 0, 4, 13_000L, true);
            assertCounts(lotOpenedData, 6, 1, 0, 0);
        }
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-2")
    @Tag("EDGE")
    void emptyDraftAuctionStreamGetsSnapshotWithZeroSeqEmptyTeamsAndZeroCounts() throws Exception {
        TestUser a = freshAuctioneer();
        String auctionId = createAuctionId(
                a.accessToken(),
                lotAuctionBody(
                        STANDARD_BUDGET,
                        STANDARD_MIN_BID,
                        STANDARD_INCREMENT,
                        null,
                        STANDARD_MIN_PLAYERS,
                        STANDARD_MAX_PLAYERS));

        try (SseConnection stream = openStream(port, auctionId)) {
            assertStreamOpened(stream);
            SseEvent snapEv = stream.nextEvent();
            Map<String, Object> snap = assertSnapshotEvent(snapEv, "DRAFT");
            assertThat(snapEv.id()).isEqualTo("0");
            assertThat(seqOf(snap)).isEqualTo(0L);
            assertThat(snap.get("lot")).isNull();
            assertThat(teamsOf(snap)).isEmpty();
            assertCounts(snap, 0, 0, 0, 0);
        }
    }

    // ------------------------------------------------------------------ AC-10: exact parity with GET /live/state

    @Test
    @Tag("AC-10")
    @Tag("BR-7")
    void liveStateMatchesSseSnapshotInDraftLiveWithOpenLotAndCompleted() throws Exception {
        LiveFixture f = standardDraftFixture();
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(f.token(), f.id(), f.team(0), logo, "t1.png", "image/png").then().statusCode(200);

        // 1. DRAFT parity
        assertSnapshotMatchesLiveState(f.id(), "DRAFT", false);

        // 2. LIVE (no lot) parity
        start(f.token(), f.id()).then().statusCode(200);
        assertSnapshotMatchesLiveState(f.id(), "LIVE", false);

        // 3. LIVE with open lot + 2 bids parity
        Map<String, Object> opened =
                stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(opened);
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
        bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 2_000L).then().statusCode(200);
        assertSnapshotMatchesLiveState(f.id(), "LIVE", false);

        // 4. LIVE after Sold parity
        sold(f.token(), f.id(), lotId, 2L).then().statusCode(200);
        assertSnapshotMatchesLiveState(f.id(), "LIVE", false);

        // 5. COMPLETED parity (and stream closes)
        complete(f.token(), f.id()).then().statusCode(200);
        assertSnapshotMatchesLiveState(f.id(), "COMPLETED", true);
    }

    private void assertSnapshotMatchesLiveState(String auctionId, String expectedStatus, boolean expectEof)
            throws Exception {
        Map<String, Object> httpState =
                stateMap(getLiveState(null, auctionId).then().statusCode(200).extract().response());
        try (SseConnection stream = openStream(port, auctionId)) {
            assertStreamOpened(stream);
            Map<String, Object> sseSnapshot = assertSnapshotEvent(stream.nextEvent(), expectedStatus);
            assertThat(withoutViewers(sseSnapshot)).isEqualTo(withoutViewers(httpState));
            if (expectEof) {
                stream.awaitEof();
            }
        }
    }

    // ------------------------------------------------------------------ EDGE: multi-auction isolation

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void eventsFromOneAuctionDoNotLeakToStreamsOfAnotherAuction() throws Exception {
        LiveFixture a1 = standardLiveFixture();
        LiveFixture a2 = standardLiveFixture();

        try (SseConnection s1 = openStream(port, a1.id());
                SseConnection s2 = openStream(port, a2.id())) {
            assertStreamOpened(s1);
            assertStreamOpened(s2);
            long a1Seq0 = seqOf(assertSnapshotEvent(s1.nextEvent(), "LIVE"));
            long a2Seq0 = seqOf(assertSnapshotEvent(s2.nextEvent(), "LIVE"));

            // Put up & bid on A1 -> only S1 receives events
            Map<String, Object> a1Opened =
                    stateMap(putUp(a1.token(), a1.id()).then().statusCode(201).extract().response());
            bid(a1.owner(0).accessToken(), a1.id(), lotIdOf(a1Opened), 0L, 1_000L).then().statusCode(200);

            assertLotOpenedEvent(s1.nextEvent(), a1Seq0 + 1);
            assertBidEvent(s1.nextEvent(), a1Seq0 + 2);
            s2.assertNoEventFor(Duration.ofMillis(350));

            // Put up on A2 -> S2 receives its own lot-opened with its own independent seq
            Map<String, Object> a2Opened =
                    stateMap(putUp(a2.token(), a2.id()).then().statusCode(201).extract().response());
            Map<String, Object> a2Event = assertLotOpenedEvent(s2.nextEvent(), a2Seq0 + 1);
            assertThat(lotOf(a2Event)).isEqualTo(lotOf(a2Opened));
            s1.assertNoEventFor(Duration.ofMillis(300));
        }
    }
}
