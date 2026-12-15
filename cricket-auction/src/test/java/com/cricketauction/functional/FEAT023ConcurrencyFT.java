package com.cricketauction.functional;

import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAcceptedEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAlreadyLeadingEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertPurseMap;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertSoldResponse;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.currentPriceOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.leadingTeamIdOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.lotVersionOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.customLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import io.restassured.response.Response;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-023 AC-4 &amp; AC-16 (and concurrency edge cases): concurrent same-version bid races across fresh lots,
 * concurrent Sold-vs-bid races across fresh lots with end-to-end purse accounting verification, concurrent
 * same-owner double-tap, and concurrent duplicate Sold calls. Every test reuses a single access token per user.
 */
@Tag("FEAT-023")
class FEAT023ConcurrencyFT extends FunctionalTestBase {

    private static final int RACE_ROUNDS = 12;
    // 2 teams with min=2, max=12 require minPlayersToStart = 14
    private static final int RACE_PLAYERS = 14;

    // ------------------------------------------------------------------ AC-4: concurrent bid race (O1 vs O2)

    @Test
    @Tag("AC-4")
    @Tag("BR-3")
    @Tag("BR-5")
    void concurrentBidsWithSameVersionProduceExactlyOne200AndOne409BidOutdatedAcross12FreshLots() throws Exception {
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                100_000L,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                2,
                RACE_ROUNDS,
                2,
                Collections.nCopies(RACE_PLAYERS, null));

        String aToken = f.token();
        String o1Token = f.owner(0).accessToken();
        String o2Token = f.owner(1).accessToken();

        for (int round = 0; round < RACE_ROUNDS; round++) {
            Map<String, Object> opened = stateMap(putUp(aToken, f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(opened);
            long o1Amount = (round % 2 == 0) ? 1_000L : 1_500L;
            long o2Amount = (round % 2 == 0) ? 1_000L : 2_500L;

            List<Response> responses = together(
                    () -> bid(o1Token, f.id(), lotId, 0L, o1Amount),
                    () -> bid(o2Token, f.id(), lotId, 0L, o2Amount));

            Response r1 = responses.get(0);
            Response r2 = responses.get(1);
            assertThat(r1.statusCode()).as("round %d r1 must not be 500", round).isNotEqualTo(500);
            assertThat(r2.statusCode()).as("round %d r2 must not be 500", round).isNotEqualTo(500);

            List<Response> ok = responses.stream().filter(r -> r.statusCode() == 200).toList();
            List<Response> conflicts = responses.stream().filter(r -> r.statusCode() == 409).toList();
            assertThat(ok).as("round %d: exactly one 200 accepted", round).hasSize(1);
            assertThat(conflicts).as("round %d: exactly one 409 BID_OUTDATED", round).hasSize(1);

            Map<String, Object> winState = assertBidAcceptedEnvelope(ok.get(0));
            long winningTeamId = leadingTeamIdOf(winState);
            long winningPrice = currentPriceOf(winState);
            assertThat(lotVersionOf(winState)).isEqualTo(1L);
            assertThat(bidsOf(winState)).hasSize(1);

            Map<String, Object> loseState = assertConflictWithState(conflicts.get(0), "BID_OUTDATED");
            assertThat(lotIdOf(loseState)).isEqualTo(lotId);
            assertThat(lotVersionOf(loseState)).isEqualTo(1L);
            assertThat(leadingTeamIdOf(loseState)).isEqualTo(winningTeamId);
            assertThat(currentPriceOf(loseState)).isEqualTo(winningPrice);

            // Close lot so next round gets a fresh lot
            sold(aToken, f.id(), lotId, 1L).then().statusCode(200);
        }

        // All 12 lots were sold cleanly (2 remaining available)
        Map<String, Object> finalState =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertCounts(finalState, RACE_PLAYERS - RACE_ROUNDS, 0, RACE_ROUNDS, 0);
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void concurrentThreeTeamMidLotRaceAtVersion1ProducesOneWinnerAndOneBidOutdated() throws Exception {
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                50_000L,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                2,
                4,
                3,
                Collections.nCopies(10, null));

        Map<String, Object> opened = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(opened);

        // O1 opens at 1,000 -> version = 1
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);

        // O2 and O3 race on version = 1
        List<Response> responses = together(
                () -> bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 1_500L),
                () -> bid(f.owner(2).accessToken(), f.id(), lotId, 1L, 2_000L));

        List<Response> ok = responses.stream().filter(r -> r.statusCode() == 200).toList();
        List<Response> conflicts = responses.stream().filter(r -> r.statusCode() == 409).toList();
        assertThat(ok).hasSize(1);
        assertThat(conflicts).hasSize(1);

        Map<String, Object> win = assertBidAcceptedEnvelope(ok.get(0));
        assertThat(lotVersionOf(win)).isEqualTo(2L);
        assertThat(bidsOf(win)).hasSize(2);

        Map<String, Object> lose = assertConflictWithState(conflicts.get(0), "BID_OUTDATED");
        assertThat(lotVersionOf(lose)).isEqualTo(2L);
        assertThat(leadingTeamIdOf(lose)).isEqualTo(leadingTeamIdOf(win));
    }

    // ------------------------------------------------------------------ AC-16: Sold vs bid concurrent race

    @Test
    @Tag("AC-16")
    @Tag("BR-5")
    @Tag("BR-6a")
    @SuppressWarnings("unchecked")
    void concurrentSoldVsBidRaceNeverAcceptsBothNever500AndKeepsPurseConsistentAcross12Rounds() throws Exception {
        long budget = 100_000L;
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                budget,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                2,
                RACE_ROUNDS,
                2,
                Collections.nCopies(RACE_PLAYERS, null));

        String aToken = f.token();
        String o1Token = f.owner(0).accessToken();
        String o2Token = f.owner(1).accessToken();

        long expectedT1Spent = 0L;
        long expectedT2Spent = 0L;
        int expectedT1Squad = 0;
        int expectedT2Squad = 0;

        for (int round = 0; round < RACE_ROUNDS; round++) {
            Map<String, Object> opened = stateMap(putUp(aToken, f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(opened);
            long playerId = lotPlayerIdOf(opened);

            // O2 places opening bid 1,000 -> version = 1, leading = T2
            bid(o2Token, f.id(), lotId, 0L, 1_000L).then().statusCode(200);

            // Race: A sends Sold(v=1) while O1 sends Bid(v=1, amount=1,500)
            List<Response> responses = together(
                    () -> sold(aToken, f.id(), lotId, 1L),
                    () -> bid(o1Token, f.id(), lotId, 1L, 1_500L));

            Response soldRes = responses.get(0);
            Response bidRes = responses.get(1);

            assertThat(soldRes.statusCode()).as("round %d sold status", round).isIn(200, 409);
            assertThat(bidRes.statusCode()).as("round %d bid status", round).isIn(200, 409);
            assertThat(soldRes.statusCode() == 200 && bidRes.statusCode() == 200)
                    .as("round %d: Sold and Bid must NEVER both succeed", round)
                    .isFalse();
            assertThat(soldRes.statusCode() == 409 && bidRes.statusCode() == 409)
                    .as("round %d: Sold and Bid must not both conflict", round)
                    .isFalse();

            if (soldRes.statusCode() == 200) {
                // Sold won -> T2 bought for 1,000 (bidCount 1); Bid rejected with NO_OPEN_LOT or LOT_CLOSING + state
                expectedT2Spent += 1_000L;
                expectedT2Squad += 1;
                assertSoldResponse(
                        soldRes,
                        playerId,
                        f.team(1),
                        1_000L,
                        1,
                        budget,
                        expectedT2Spent,
                        budget - expectedT2Spent,
                        expectedT2Squad,
                        RACE_ROUNDS);

                String bidErr = bidRes.path("errorCode");
                assertThat(bidErr).as("round %d bid conflict code", round).isIn("NO_OPEN_LOT", "LOT_CLOSING");
                assertConflictWithState(bidRes, bidErr);

                Map<String, Object> liveAfter =
                        stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
                assertThat(liveAfter.get("lot")).isNull();
            } else {
                // Bid won -> O1 leads at 1,500 (version 2); Sold rejected with BID_OUTDATED + state
                Map<String, Object> bidWin = assertBidAcceptedEnvelope(bidRes);
                assertThat(lotVersionOf(bidWin)).isEqualTo(2L);
                assertThat(leadingTeamIdOf(bidWin)).isEqualTo(f.team(0));
                assertThat(currentPriceOf(bidWin)).isEqualTo(1_500L);

                Map<String, Object> soldConflictState = assertConflictWithState(soldRes, "BID_OUTDATED");
                assertThat(lotIdOf(soldConflictState)).isEqualTo(lotId);
                assertThat(lotVersionOf(soldConflictState)).isEqualTo(2L);
                assertThat(leadingTeamIdOf(soldConflictState)).isEqualTo(f.team(0));

                // Close lot cleanly to T1 at version 2 so next round starts fresh
                expectedT1Spent += 1_500L;
                expectedT1Squad += 1;
                assertSoldResponse(
                        sold(aToken, f.id(), lotId, 2L),
                        playerId,
                        f.team(0),
                        1_500L,
                        2,
                        budget,
                        expectedT1Spent,
                        budget - expectedT1Spent,
                        expectedT1Squad,
                        RACE_ROUNDS);
            }
        }

        // End-to-end accounting invariants across all 12 rounds
        assertThat(expectedT1Squad + expectedT2Squad).isEqualTo(RACE_ROUNDS);
        Map<String, Object> t1 = getTeam(f.id(), f.team(0)).then().statusCode(200).extract().path("$");
        Map<String, Object> t2 = getTeam(f.id(), f.team(1)).then().statusCode(200).extract().path("$");
        assertPurseMap(
                (Map<String, Object>) t1.get("purse"),
                budget,
                expectedT1Spent,
                budget - expectedT1Spent,
                expectedT1Squad,
                RACE_ROUNDS);
        assertPurseMap(
                (Map<String, Object>) t2.get("purse"),
                budget,
                expectedT2Spent,
                budget - expectedT2Spent,
                expectedT2Squad,
                RACE_ROUNDS);

        Map<String, Object> finalLive =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertCounts(finalLive, RACE_PLAYERS - RACE_ROUNDS, 0, RACE_ROUNDS, 0);
    }

    // ------------------------------------------------------------------ Concurrency edge cases: double-tap & duplicate Sold

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void concurrentDoubleTapBySameOwnerProducesOneAcceptedAndOneAlreadyLeading() throws Exception {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        String o1Token = f.owner(0).accessToken();

        List<Response> responses = together(
                () -> bid(o1Token, f.id(), lotId, 0L, 1_000L),
                () -> bid(o1Token, f.id(), lotId, 0L, 1_000L));

        assertThat(responses).allSatisfy(r -> assertThat(r.statusCode()).isEqualTo(200));
        List<Response> accepted = responses.stream().filter(r -> Boolean.TRUE.equals(r.path("accepted"))).toList();
        List<Response> ignored = responses.stream().filter(r -> Boolean.FALSE.equals(r.path("accepted"))).toList();
        assertThat(accepted).hasSize(1);
        assertThat(ignored).hasSize(1);

        assertBidAcceptedEnvelope(accepted.get(0));
        assertBidAlreadyLeadingEnvelope(ignored.get(0));

        Map<String, Object> live = stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotVersionOf(live)).isEqualTo(1L);
        assertThat(bidsOf(live)).hasSize(1);
    }

    @Test
    @Tag("AC-9")
    @Tag("EDGE")
    @SuppressWarnings("unchecked")
    void concurrentDuplicateSoldCallsNeverDoubleChargePurseAndReturn200OrLotClosing() throws Exception {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        long playerId = lotPlayerIdOf(open);
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);

        List<Response> responses = together(
                () -> sold(f.token(), f.id(), lotId, 1L),
                () -> sold(f.token(), f.id(), lotId, 1L));

        assertThat(responses).allSatisfy(r -> assertThat(r.statusCode()).isIn(200, 409));
        List<Response> ok = responses.stream().filter(r -> r.statusCode() == 200).toList();
        assertThat(ok).hasSizeBetween(1, 2);
        for (Response r : ok) {
            assertSoldResponse(r, playerId, f.team(0), 1_000L, 1, 15_000L, 1_000L, 14_000L, 1, 4);
        }
        for (Response r : responses) {
            if (r.statusCode() == 409) {
                assertConflictWithState(r, "LOT_CLOSING");
            }
        }

        // Purse charged exactly once
        Map<String, Object> t1 = getTeam(f.id(), f.team(0)).then().statusCode(200).extract().path("$");
        assertPurseMap((Map<String, Object>) t1.get("purse"), 15_000L, 1_000L, 14_000L, 1, 4);
    }
}
