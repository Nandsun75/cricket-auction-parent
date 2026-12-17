package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.slab;
import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_BUDGET;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MAX_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_TEAM_COUNT;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.assertOpenLotBeforeBids;
import static com.cricketauction.functional.LiveLotTestHelper.assertTeamsUniform;
import static com.cricketauction.functional.LiveLotTestHelper.assertValidUuid;
import static com.cricketauction.functional.LiveLotTestHelper.customDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.customLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotsPath;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.teamsOf;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-007 AC-1..AC-6, AC-13 (and BR-1..BR-8): putting up a random AVAILABLE player, opening price
 * (minBid vs basePrice, with and without bid slabs), maxBid &amp; canBid calculation (including pool shorter
 * than k, UNSOLD exclusion, k = 0, clamping at 0, and canBid = false), exhausting all distinct players,
 * one lot at a time (including concurrent put-ups), and BR-8 separation from team reads.
 */
@Tag("FEAT-007")
class FEAT007PutUpAndMaxBidFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1: put up a random player

    @Test
    @Tag("AC-1")
    @Tag("AC-3")
    @Tag("BR-1")
    @Tag("BR-3")
    @Tag("BR-4")
    @Tag("BR-6")
    @Tag("BR-8")
    void putUpRandomAvailablePlayerReturns201WithExactLiveStateAndUpdatesPlayerStatus() {
        LiveFixture f = standardDraftFixture();

        // Give T1 a logo and all 7 players a photo? Give T1 a logo and P1..P7 a mix so we verify URLs cleanly
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(f.token(), f.id(), f.team(0), logo, "t1.png", "image/png").then().statusCode(200);
        String expectedT1Logo = "/api/v1/auctions/" + f.id() + "/teams/" + f.team(0) + "/logo";

        // Upload photo to every player so whichever random player is chosen, photoUrl is verified non-null on at least one test
        byte[] jpeg = validSmallJpeg();
        for (long pid : f.playerIds()) {
            putPhoto(f.token(), f.id(), pid, jpeg, "p.jpg", "image/jpeg").then().statusCode(200);
        }

        start(f.token(), f.id()).then().statusCode(200);

        long seqBefore = seqOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()));

        Instant sentAt = Instant.now();
        Response response = given().auth().oauth2(f.token())
                .header("X-Request-Id", "ft-feat007-putup-1")
                .post(lotsPath(f.id()));
        Instant receivedAt = Instant.now();

        response.then().statusCode(201).header("X-Request-Id", equalTo("ft-feat007-putup-1"));
        Map<String, Object> state = stateMap(response);

        // AC-1 + AC-3: openingPrice=1000, bidOptions=[1000,1500,2500], currentRaise=500, maxBid=13000, canBid=true, counts={6,1,0,0}
        assertOpenLotBeforeBids(
                state,
                1_000L,
                List.of(1_000L, 1_500L, 2_500L),
                500L,
                f,
                13_000L,
                true,
                6,
                1,
                0,
                0);
        assertThat(seqOf(state)).isGreaterThan(seqBefore);

        Instant openedAt = Instant.parse((String) lotOf(state).get("openedAt"));
        assertThat(openedAt).isBetween(sentAt.minusSeconds(2), receivedAt.plusSeconds(2));

        long pickedPlayerId = lotPlayerIdOf(state);
        assertThat(lotPlayerOf(state).get("basePrice")).isNull();
        assertThat(lotPlayerOf(state).get("photoUrl"))
                .isEqualTo("/api/v1/auctions/" + f.id() + "/players/" + pickedPlayerId + "/photo");
        assertThat(teamsOf(state).get(0).get("logoUrl")).isEqualTo(expectedT1Logo);
        assertThat(teamsOf(state).get(1).get("logoUrl")).isNull();

        // GET .../players?status=IN_BIDDING returns exactly that player
        Response inBiddingRes = listPlayersByStatus(null, f.id(), "IN_BIDDING");
        inBiddingRes.then().statusCode(200);
        List<Map<String, Object>> inBidding = inBiddingRes.path("$");
        assertThat(inBidding).hasSize(1);
        assertThat(((Number) inBidding.get(0).get("id")).longValue()).isEqualTo(pickedPlayerId);
        assertThat(inBidding.get(0).get("status")).isEqualTo("IN_BIDDING");

        // BR-8: team reads show only purse, never maxBid or canBid even while a lot is open
        Response teamsList = listTeams(f.id());
        teamsList.then().statusCode(200);
        assertThat(teamsList.asString()).doesNotContain("\"maxBid\"").doesNotContain("\"canBid\"");
        Response teamOne = getTeam(f.id(), f.team(0));
        teamOne.then().statusCode(200);
        assertThat(teamOne.asString()).doesNotContain("\"maxBid\"").doesNotContain("\"canBid\"");
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("EDGE")
    void putUpIgnoresAnyRequestBodyAndContentType() {
        LiveFixture f1 = standardLiveFixture();
        Response withJsonBody = given().auth().oauth2(f1.token())
                .contentType(ContentType.JSON)
                .body(Map.of("playerId", f1.player(0), "openingPrice", 999_999L, "extra", "ignored"))
                .post(lotsPath(f1.id()));
        withJsonBody.then().statusCode(201);
        Map<String, Object> state1 = stateMap(withJsonBody);
        assertOpenLotBeforeBids(state1, 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f1, 13_000L, true, 6, 1, 0, 0);
        assertThat(lotPlayerOf(state1).get("photoUrl")).isNull();

        LiveFixture f2 = standardLiveFixture();
        Response withTextBody = given().auth().oauth2(f2.token())
                .contentType("text/plain")
                .body("arbitrary non-json body")
                .post(lotsPath(f2.id()));
        withTextBody.then().statusCode(201);
        assertOpenLotBeforeBids(
                stateMap(withTextBody), 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f2, 13_000L, true, 6, 1, 0, 0);
    }

    // ------------------------------------------------------------------ AC-2: base price opens the lot

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void playerBasePriceSetsOpeningPriceAndBidOptions() {
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                STANDARD_BUDGET,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                STANDARD_MIN_PLAYERS,
                STANDARD_MAX_PLAYERS,
                STANDARD_TEAM_COUNT,
                Collections.nCopies(7, 2_000L));

        Response res = putUp(f.token(), f.id());
        res.then().statusCode(201);
        Map<String, Object> state = stateMap(res);

        // openingPrice = 2000, bidOptions = [2000, 2500, 3500], reserve = 2 * 2000 = 4000 -> maxBid = 11000
        assertOpenLotBeforeBids(
                state, 2_000L, List.of(2_000L, 2_500L, 3_500L), 500L, f, 11_000L, true, 6, 1, 0, 0);
        assertThat(((Number) lotPlayerOf(state).get("basePrice")).longValue()).isEqualTo(2_000L);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    @Tag("EDGE")
    void openingPriceAtBidSlabThresholdUsesSlabRaiseForBidOptions() {
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                100_000L,
                1_000L,
                500L,
                List.of(slab(10_000L, 1_000L), slab(50_000L, 5_000L)),
                2,
                3,
                2,
                Collections.nCopies(6, 10_000L));

        Response res = putUp(f.token(), f.id());
        res.then().statusCode(201);
        Map<String, Object> state = stateMap(res);

        // openingPrice = 10000 hits first slab (increment = 1000) -> bidOptions = [10000, 11000, 13000]
        // k = 2 - 0 - 1 = 1 -> reserve = 10000 -> maxBid = 90000
        assertOpenLotBeforeBids(
                state, 10_000L, List.of(10_000L, 11_000L, 13_000L), 1_000L, f, 90_000L, true, 5, 1, 0, 0);
    }

    // ------------------------------------------------------------------ AC-3: maxBid & canBid

    @Test
    @Tag("AC-3")
    @Tag("BR-3")
    @Tag("BR-7")
    void putUpSucceedsWhenNoTeamCanBidAndSetsCanBidFalse() {
        // AC-3: all 7 players with basePrice 5,000 and budget 12,000 (minBid 500, inc 500, min 3, max 4)
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                12_000L,
                500L,
                500L,
                null,
                3,
                4,
                2,
                Collections.nCopies(7, 5_000L));

        Response res = putUp(f.token(), f.id());
        res.then().statusCode(201);
        Map<String, Object> state = stateMap(res);

        // reserve = 2 * 5,000 = 10,000 -> maxBid = 2,000 < openingPrice 5,000 -> canBid = false
        assertOpenLotBeforeBids(
                state, 5_000L, List.of(5_000L, 5_500L, 6_500L), 500L, f, 2_000L, false, 6, 1, 0, 0);

        // Auctioneer can then mark the unbiddable lot unsold -> 200
        Response unsoldRes = unsold(f.token(), f.id(), lotIdOf(state), 0L);
        unsoldRes.then().statusCode(200);
        assertNoOpenLotState(stateMap(unsoldRes), "LIVE", f, 6, 0, 0, 1);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-7")
    @Tag("EDGE")
    void maxBidClampsAtZeroWhenReserveExceedsRemainingAndAllowsExactBoundaryCanBid() {
        // Reserve > remaining: budget 10,000, minBid 500, inc 500, min 3, max 4, all 7 players at basePrice 6,000
        // reserve = 2 * 6,000 = 12,000 > 10,000 -> maxBid clamped to 0, canBid = false
        LiveFixture clamped = customLiveFixture(
                freshAuctioneer(),
                10_000L,
                500L,
                500L,
                null,
                3,
                4,
                2,
                Collections.nCopies(7, 6_000L));

        Response clampedRes = putUp(clamped.token(), clamped.id());
        clampedRes.then().statusCode(201);
        assertOpenLotBeforeBids(
                stateMap(clampedRes), 6_000L, List.of(6_000L, 6_500L, 7_500L), 500L, clamped, 0L, false, 6, 1, 0, 0);

        // Exact boundary maxBid == openingPrice -> canBid = true:
        // budget 15,000, minBid 1,000, inc 500, min 3, max 4, all 7 players at basePrice 5,000
        // reserve = 2 * 5,000 = 10,000 -> maxBid = 5,000 == openingPrice -> canBid = true
        LiveFixture exact = customLiveFixture(
                freshAuctioneer(),
                15_000L,
                1_000L,
                500L,
                null,
                3,
                4,
                2,
                Collections.nCopies(7, 5_000L));

        Response exactRes = putUp(exact.token(), exact.id());
        exactRes.then().statusCode(201);
        assertOpenLotBeforeBids(
                stateMap(exactRes), 5_000L, List.of(5_000L, 5_500L, 6_500L), 500L, exact, 5_000L, true, 6, 1, 0, 0);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-7")
    @Tag("EDGE")
    void maxBidSortsCheapestAvailablePoolExcludingOnTheBlockPlayer() {
        // Mixed base prices: null (=1000), 2000, and five players at 4000
        List<Long> basePrices = Arrays.asList(null, 2_000L, 4_000L, 4_000L, 4_000L, 4_000L, 4_000L);
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                STANDARD_BUDGET,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                STANDARD_MIN_PLAYERS,
                STANDARD_MAX_PLAYERS,
                STANDARD_TEAM_COUNT,
                basePrices);

        Map<Long, Long> openingByPlayerId = new LinkedHashMap<>();
        for (int i = 0; i < f.playerIds().size(); i++) {
            Long bp = basePrices.get(i);
            openingByPlayerId.put(f.player(i), bp == null ? STANDARD_MIN_BID : bp);
        }

        Response res = putUp(f.token(), f.id());
        res.then().statusCode(201);
        Map<String, Object> state = stateMap(res);
        long pickedId = lotPlayerIdOf(state);
        long expectedOpening = openingByPlayerId.get(pickedId);

        // Compute expected reserve from the 2 cheapest remaining AVAILABLE players (excluding pickedId)
        List<Long> remainingPool = new ArrayList<>();
        for (Map.Entry<Long, Long> e : openingByPlayerId.entrySet()) {
            if (e.getKey() != pickedId) {
                remainingPool.add(e.getValue());
            }
        }
        remainingPool.sort(Comparator.naturalOrder());
        long expectedReserve = remainingPool.get(0) + remainingPool.get(1);
        long expectedMaxBid = Math.max(0L, STANDARD_BUDGET - expectedReserve);
        boolean expectedCanBid = expectedMaxBid >= expectedOpening;

        assertOpenLotBeforeBids(
                state,
                expectedOpening,
                List.of(expectedOpening, expectedOpening + 500L, expectedOpening + 1_500L),
                500L,
                f,
                expectedMaxBid,
                expectedCanBid,
                6,
                1,
                0,
                0);
    }

    // ------------------------------------------------------------------ AC-4: pool shorter than k & UNSOLD excluded

    @Test
    @Tag("AC-4")
    @Tag("BR-7")
    void maxBidPadsShortPoolWithMinBidAndExcludesUnsoldPlayers() {
        // AC-4: budget 15,000, minBid 1,000, inc 500, min 3, max 4 (k = 2), 7 players each basePrice = 3,000
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                STANDARD_BUDGET,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                STANDARD_MIN_PLAYERS,
                STANDARD_MAX_PLAYERS,
                STANDARD_TEAM_COUNT,
                Collections.nCopies(7, 3_000L));

        // First 5 lots: pool still has >= 2 AVAILABLE players at 3,000 -> reserve = 6,000 -> maxBid = 9,000
        for (int i = 1; i <= 5; i++) {
            Response opened = putUp(f.token(), f.id());
            opened.then().statusCode(201);
            Map<String, Object> state = stateMap(opened);
            assertOpenLotBeforeBids(
                    state,
                    3_000L,
                    List.of(3_000L, 3_500L, 4_500L),
                    500L,
                    f,
                    9_000L,
                    true,
                    7 - i,
                    1,
                    0,
                    i - 1);
            unsold(f.token(), f.id(), lotIdOf(state), 0L).then().statusCode(200);
        }

        // 6th put-up: 1 AVAILABLE player at 3,000 (5 UNSOLD excluded) -> reserve = 3,000 + 1,000 = 4,000 -> maxBid = 11,000
        Response sixth = putUp(f.token(), f.id());
        sixth.then().statusCode(201);
        Map<String, Object> sixthState = stateMap(sixth);
        assertOpenLotBeforeBids(
                sixthState,
                3_000L,
                List.of(3_000L, 3_500L, 4_500L),
                500L,
                f,
                11_000L,
                true,
                1,
                1,
                0,
                5);

        unsold(f.token(), f.id(), lotIdOf(sixthState), 0L).then().statusCode(200);

        // 7th put-up (boundary: 0 AVAILABLE in pool, 6 UNSOLD excluded) -> reserve = 2 * minBid(1,000) = 2,000 -> maxBid = 13,000
        Response seventh = putUp(f.token(), f.id());
        seventh.then().statusCode(201);
        assertOpenLotBeforeBids(
                stateMap(seventh),
                3_000L,
                List.of(3_000L, 3_500L, 4_500L),
                500L,
                f,
                13_000L,
                true,
                0,
                1,
                0,
                6);
    }

    // ------------------------------------------------------------------ AC-5: each player once, then NO_PLAYER_AVAILABLE

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    @Tag("BR-5")
    void sevenPutUpsAndUnsoldsCoverAllDistinctPlayersAndEighthReturnsNoPlayerAvailableWithState() {
        LiveFixture f = standardLiveFixture();
        Set<Long> seenPlayers = new LinkedHashSet<>();
        Set<String> seenLotIds = new LinkedHashSet<>();

        for (int i = 1; i <= 7; i++) {
            Response opened = putUp(f.token(), f.id());
            opened.then().statusCode(201);
            Map<String, Object> openState = stateMap(opened);

            String lotId = lotIdOf(openState);
            assertValidUuid(lotId);
            seenLotIds.add(lotId);
            seenPlayers.add(lotPlayerIdOf(openState));
            assertCounts(openState, 7 - i, 1, 0, i - 1);

            Response closed = unsold(f.token(), f.id(), lotId, 0L);
            closed.then().statusCode(200);
            assertNoOpenLotState(stateMap(closed), "LIVE", f, 7 - i, 0, 0, i);
        }

        assertThat(seenPlayers).containsExactlyInAnyOrderElementsOf(f.playerIds());
        assertThat(seenLotIds).hasSize(7);

        // 8th put-up -> 409 NO_PLAYER_AVAILABLE carrying live state (Q43 / BR-5)
        Response eighth = putUp(f.token(), f.id());
        Map<String, Object> embeddedState = assertConflictWithState(eighth, "NO_PLAYER_AVAILABLE");
        assertNoOpenLotState(embeddedState, "LIVE", f, 0, 0, 0, 7);

        // Adding a brand new AVAILABLE player while LIVE lets put-up succeed again with that player
        long p8 = createPlayerId(
                f.token(), f.id(), validPlayerWithoutPhone("FreshEight", "Star", "BATSMAN", 2_000L));
        Response ninth = putUp(f.token(), f.id());
        ninth.then().statusCode(201);
        Map<String, Object> ninthState = stateMap(ninth);
        assertThat(lotPlayerIdOf(ninthState)).isEqualTo(p8);
        assertCounts(ninthState, 0, 1, 0, 7);
    }

    // ------------------------------------------------------------------ AC-6: one lot at a time

    @Test
    @Tag("AC-6")
    @Tag("BR-2")
    @Tag("BR-5")
    void putUpWhileLotOpenReturnsLotAlreadyOpenWithEmbeddedLiveState() {
        LiveFixture f = standardLiveFixture();

        Response first = putUp(f.token(), f.id());
        first.then().statusCode(201);
        Map<String, Object> openState = stateMap(first);
        String openLotId = lotIdOf(openState);
        long openPlayerId = lotPlayerIdOf(openState);
        long seqAfterFirst = seqOf(openState);

        Response second = putUp(f.token(), f.id());
        Map<String, Object> conflictState = assertConflictWithState(second, "LOT_ALREADY_OPEN");
        assertThat(lotIdOf(conflictState)).isEqualTo(openLotId);
        assertThat(lotPlayerIdOf(conflictState)).isEqualTo(openPlayerId);
        assertThat(seqOf(conflictState)).isEqualTo(seqAfterFirst);
        assertCounts(conflictState, 6, 1, 0, 0);
        assertTeamsUniform(
                conflictState, f.teams(), f.teamNames(), f.budget(), 0, f.maxPlayers(), 13_000L, true);

        // Live state unchanged
        Response liveRead = getLiveState(null, f.id());
        liveRead.then().statusCode(200);
        assertThat(lotIdOf(stateMap(liveRead))).isEqualTo(openLotId);
        assertThat(seqOf(stateMap(liveRead))).isEqualTo(seqAfterFirst);
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void concurrentPutUpRequestsOpenExactlyOneLotAndRejectTheOtherWithLotAlreadyOpen() throws Exception {
        LiveFixture f = standardLiveFixture();

        List<Response> responses = together(() -> putUp(f.token(), f.id()), () -> putUp(f.token(), f.id()));

        List<Response> created = responses.stream().filter(r -> r.statusCode() == 201).toList();
        List<Response> conflicts = responses.stream().filter(r -> r.statusCode() == 409).toList();
        assertThat(created).hasSize(1);
        assertThat(conflicts).hasSize(1);

        String winningLotId = lotIdOf(stateMap(created.get(0)));
        Map<String, Object> conflictState = assertConflictWithState(conflicts.get(0), "LOT_ALREADY_OPEN");
        assertThat(lotIdOf(conflictState)).isEqualTo(winningLotId);
        assertCounts(conflictState, 6, 1, 0, 0);
    }

    // ------------------------------------------------------------------ AC-13: k = 0 (min=1, max=1)

    @Test
    @Tag("AC-13")
    @Tag("BR-7")
    void minOneMaxOneReservesNothingSoMaxBidEqualsFullRemaining() {
        // AC-13: min 1, max 1, T = 2, 3 players without base price (R = 2), budget 15,000, minBid 1,000, inc 500
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                STANDARD_BUDGET,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                1,
                1,
                2,
                Collections.nCopies(3, null));

        Response res = putUp(f.token(), f.id());
        res.then().statusCode(201);
        assertOpenLotBeforeBids(
                stateMap(res), 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f, 15_000L, true, 2, 1, 0, 0);

        // Even with high basePrice = 10,000 on all 3 players, k = 0 means reserve = 0 -> maxBid = 15,000, canBid = true
        LiveFixture fHighBase = customLiveFixture(
                freshAuctioneer(),
                STANDARD_BUDGET,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                1,
                1,
                2,
                Collections.nCopies(3, 10_000L));

        Response resHigh = putUp(fHighBase.token(), fHighBase.id());
        resHigh.then().statusCode(201);
        assertOpenLotBeforeBids(
                stateMap(resHigh),
                10_000L,
                List.of(10_000L, 10_500L, 11_500L),
                500L,
                fHighBase,
                15_000L,
                true,
                2,
                1,
                0,
                0);
    }
}
