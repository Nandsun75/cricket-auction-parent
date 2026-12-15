package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAcceptedEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertPurseMap;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertSoldResponse;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertTeamLiveState;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.currentPriceOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.leadingTeamIdOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.LiveBiddingTestHelper.lotVersionOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveBiddingTestHelper.soldPath;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_BUDGET;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertLiveStateEnvelope;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoFullPhones;
import static com.cricketauction.functional.LiveLotTestHelper.customLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.sendRaw;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveLotTestHelper.RawResponse;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-023 AC-8..AC-15 (and BR-6, BR-6a, BR-7, BR-8): marking a lot Sold, verifying team purse,
 * {@code players?soldTeamId=}, and {@code live/state}, safe retry (immediately and after a subsequent lot opens),
 * Sold error handling &amp; validation / 415, Unsold with bids ({@code LOT_HAS_BIDS}), maxBid recalculation after a
 * sale, squad-full enforcement ({@code SQUAD_FULL}), sold player lock ({@code PLAYER_LOCKED}), and Complete keeping
 * sales intact.
 */
@Tag("FEAT-023")
class FEAT023SoldAndEffectsFT extends FunctionalTestBase {

    /** Helper: opens one lot, places O1=1,000 and O2=2,000, and returns { lotId, playerId }. */
    private record TwoBidLot(String lotId, long playerId) {}

    private static TwoBidLot openAndPlaceTwoBids(LiveFixture f) {
        Map<String, Object> opened = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(opened);
        long playerId = lotPlayerIdOf(opened);
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
        bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 2_000L).then().statusCode(200);
        return new TwoBidLot(lotId, playerId);
    }

    // ------------------------------------------------------------------ AC-8, AC-9, AC-12: Sold, safe retry & next maxBid

    @Test
    @Tag("AC-8")
    @Tag("AC-9")
    @Tag("AC-12")
    @Tag("BR-6")
    @Tag("BR-7")
    @Tag("BR-8")
    @SuppressWarnings("unchecked")
    void soldPersistsSaleUpdatesPurseAndLiveStateSupportsSafeRetryAcrossNextLotAndRecalculatesMaxBid() {
        LiveFixture f = standardLiveFixture();
        TwoBidLot lot1 = openAndPlaceTwoBids(f);
        long seqBeforeSold = seqOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()));

        // AC-8: A sells P to T2 at version 2
        Instant beforeSold = Instant.now();
        Response soldRes = given().auth().oauth2(f.token())
                .header("X-Request-Id", "ft-feat023-sold-1")
                .contentType(ContentType.JSON)
                .body(Map.of("lotId", lot1.lotId(), "version", 2))
                .post(soldPath(f.id()));
        Instant afterSold = Instant.now();

        soldRes.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat023-sold-1"));
        assertNoFullPhones(soldRes, f);
        Map<String, Object> firstSaleBody = assertSoldResponse(
                soldRes, lot1.playerId(), f.team(1), 2_000L, 2, 15_000L, 2_000L, 13_000L, 1, 4);
        String soldAtStr = (String) ((Map<String, Object>) firstSaleBody.get("sale")).get("soldAt");
        Instant soldAt = Instant.parse(soldAtStr);
        assertThat(soldAt).isBetween(beforeSold.minusSeconds(2), afterSold.plusSeconds(2));

        // GET .../teams/{T2} shows updated purse (and no maxBid/canBid)
        Response t2Res = getTeam(f.id(), f.team(1));
        t2Res.then().statusCode(200);
        assertThat(t2Res.asString()).doesNotContain("\"maxBid\"").doesNotContain("\"canBid\"");
        Map<String, Object> t2 = t2Res.path("$");
        assertPurseMap((Map<String, Object>) t2.get("purse"), 15_000L, 2_000L, 13_000L, 1, 4);

        // GET .../teams/{T1} purse unchanged
        Map<String, Object> t1 = getTeam(f.id(), f.team(0)).then().statusCode(200).extract().path("$");
        assertPurseMap((Map<String, Object>) t1.get("purse"), 15_000L, 0L, 15_000L, 0, 4);

        // GET .../players?soldTeamId={T2} returns P with status SOLD, soldPrice=2000, soldTeamId=T2, soldAt
        List<Map<String, Object>> t2Players =
                listPlayersBySoldTeamId(null, f.id(), f.team(1)).then().statusCode(200).extract().path("$");
        assertThat(t2Players).hasSize(1);
        Map<String, Object> soldPlayer = t2Players.get(0);
        assertThat(((Number) soldPlayer.get("id")).longValue()).isEqualTo(lot1.playerId());
        assertThat(soldPlayer.get("status")).isEqualTo("SOLD");
        assertThat(((Number) soldPlayer.get("soldPrice")).longValue()).isEqualTo(2_000L);
        assertThat(((Number) soldPlayer.get("soldTeamId")).longValue()).isEqualTo(f.team(1));
        assertThat((String) soldPlayer.get("soldAt")).isNotBlank().endsWith("Z");
        Instant.parse((String) soldPlayer.get("soldAt"));

        // GET .../players?soldTeamId={T1} returns empty; IN_BIDDING empty; SOLD has 1
        assertThat((List<?>) listPlayersBySoldTeamId(null, f.id(), f.team(0)).then().statusCode(200).extract().path("$"))
                .isEmpty();
        assertThat((List<?>) listPlayersByStatus(null, f.id(), "IN_BIDDING").then().statusCode(200).extract().path("$"))
                .isEmpty();
        assertThat((List<?>) listPlayersByStatus(null, f.id(), "SOLD").then().statusCode(200).extract().path("$"))
                .hasSize(1);

        // GET .../live/state shows lot = null, counts.sold = 1, T2 remaining=13000/squadSize=1, maxBid=null/canBid=null
        Map<String, Object> liveAfterSold =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertLiveStateEnvelope(liveAfterSold, "LIVE");
        assertThat(seqOf(liveAfterSold)).isGreaterThan(seqBeforeSold);
        assertThat(liveAfterSold.get("lot")).isNull();
        assertCounts(liveAfterSold, 6, 0, 1, 0);
        assertTeamLiveState(liveAfterSold, f.team(0), 15_000L, 0, 4, null, null);
        assertTeamLiveState(liveAfterSold, f.team(1), 13_000L, 1, 4, null, null);

        // AC-9 part 1: immediate safe retry with same lotId -> 200 with exact same sale & purse unchanged
        Response retryImmediate = sold(f.token(), f.id(), lot1.lotId(), 2L);
        retryImmediate.then().statusCode(200);
        assertThat((Map<String, Object>) retryImmediate.path("$")).isEqualTo(firstSaleBody);

        Map<String, Object> t2AfterRetry1 = getTeam(f.id(), f.team(1)).then().statusCode(200).extract().path("$");
        assertPurseMap((Map<String, Object>) t2AfterRetry1.get("purse"), 15_000L, 2_000L, 13_000L, 1, 4);

        // AC-12: A puts up the next player (pool 5 at 1,000) -> T2 maxBid = 12,000 (k=1, reserve 1,000), T1 maxBid = 13,000
        Map<String, Object> lot2State = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lot2Id = lotIdOf(lot2State);
        assertThat(lot2Id).isNotEqualTo(lot1.lotId());
        assertCounts(lot2State, 5, 1, 1, 0);
        assertTeamLiveState(lot2State, f.team(0), 15_000L, 0, 4, 13_000L, true);
        assertTeamLiveState(lot2State, f.team(1), 13_000L, 1, 4, 12_000L, true);

        // AC-9 part 2 (BR-6): safe retry with lot1's lotId EVEN AFTER lot2 has opened -> 200 with exact same lot1 sale,
        // lot2 stays open untouched, and T2 purse remains unchanged
        Response retryAfterNextLot = sold(f.token(), f.id(), lot1.lotId(), 2L);
        retryAfterNextLot.then().statusCode(200);
        assertThat((Map<String, Object>) retryAfterNextLot.path("$")).isEqualTo(firstSaleBody);

        Map<String, Object> liveAfterRetry2 =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotIdOf(liveAfterRetry2)).isEqualTo(lot2Id);
        assertCounts(liveAfterRetry2, 5, 1, 1, 0);
        Map<String, Object> t2AfterRetry2 = getTeam(f.id(), f.team(1)).then().statusCode(200).extract().path("$");
        assertPurseMap((Map<String, Object>) t2AfterRetry2.get("purse"), 15_000L, 2_000L, 13_000L, 1, 4);
    }

    @Test
    @Tag("AC-9")
    @Tag("BR-6")
    @Tag("EDGE")
    void soldIgnoresExtraJsonFieldsAndUnsoldLotIdIsNotTreatedAsSafeRetry() {
        LiveFixture f = standardLiveFixture();

        // Lot 1 marked UNSOLD
        Map<String, Object> lot1 = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String unsoldLotId = lotIdOf(lot1);
        unsold(f.token(), f.id(), unsoldLotId, 0L).then().statusCode(200);

        // Calling Sold with an UNSOLD lotId -> 409 NO_OPEN_LOT with embedded state (never 200)
        Map<String, Object> noOpenState =
                assertConflictWithState(sold(f.token(), f.id(), unsoldLotId, 0L), "NO_OPEN_LOT");
        assertThat(noOpenState.get("lot")).isNull();
        assertCounts(noOpenState, 6, 0, 0, 1);

        // Lot 2 sold with unknown extra JSON fields -> 200
        Map<String, Object> lot2 = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lot2Id = lotIdOf(lot2);
        long p2Id = lotPlayerIdOf(lot2);
        bid(f.owner(0).accessToken(), f.id(), lot2Id, 0L, 1_000L).then().statusCode(200);

        Map<String, Object> soldBodyWithExtra = new LinkedHashMap<>();
        soldBodyWithExtra.put("lotId", lot2Id);
        soldBodyWithExtra.put("version", 1);
        soldBodyWithExtra.put("note", "extra ignored");
        Response soldRes = sold(f.token(), f.id(), soldBodyWithExtra);
        assertSoldResponse(soldRes, p2Id, f.team(0), 1_000L, 1, 15_000L, 1_000L, 14_000L, 1, 4);
    }

    // ------------------------------------------------------------------ AC-10: Sold errors, validation & 415

    @Test
    @Tag("AC-10")
    @Tag("BR-6")
    @Tag("BR-6a")
    void soldRejectsNoOpenLotNoBidsWrongLotIdAndOutdatedVersionWithEmbeddedStateKeepingLotOpen() {
        LiveFixture f = standardLiveFixture();

        // 1. No lot open -> 409 NO_OPEN_LOT with embedded state
        Map<String, Object> noLotState =
                assertConflictWithState(sold(f.token(), f.id(), UUID.randomUUID().toString(), 0L), "NO_OPEN_LOT");
        assertThat(noLotState.get("lot")).isNull();
        assertCounts(noLotState, 7, 0, 0, 0);

        // 2. Open lot with 0 bids
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);

        // BR-6a: BID_OUTDATED before NO_BIDS when version != 0 on a 0-bid lot
        Map<String, Object> outdatedZeroBidState =
                assertConflictWithState(sold(f.token(), f.id(), lotId, 1L), "BID_OUTDATED");
        assertThat(lotIdOf(outdatedZeroBidState)).isEqualTo(lotId);
        assertThat(lotVersionOf(outdatedZeroBidState)).isEqualTo(0L);

        // Matching version 0 with 0 bids -> 409 NO_BIDS with state; lot stays open
        Map<String, Object> noBidsState = assertConflictWithState(sold(f.token(), f.id(), lotId, 0L), "NO_BIDS");
        assertThat(lotIdOf(noBidsState)).isEqualTo(lotId);
        assertThat(bidsOf(noBidsState)).isEmpty();

        // Wrong lotId while lot open -> 409 NO_OPEN_LOT with open lot state (even if version is also wrong: BR-6a)
        Map<String, Object> wrongLotState =
                assertConflictWithState(sold(f.token(), f.id(), UUID.randomUUID().toString(), 99L), "NO_OPEN_LOT");
        assertThat(lotIdOf(wrongLotState)).isEqualTo(lotId);

        // 3. Place two bids (version becomes 2)
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
        bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 2_000L).then().statusCode(200);

        // Outdated version (0, 1) and future version (3) -> 409 BID_OUTDATED with state showing version=2, lot stays open
        for (long wrongVersion : List.of(0L, 1L, 3L)) {
            Map<String, Object> outdatedState =
                    assertConflictWithState(sold(f.token(), f.id(), lotId, wrongVersion), "BID_OUTDATED");
            assertThat(lotIdOf(outdatedState)).isEqualTo(lotId);
            assertThat(lotVersionOf(outdatedState)).isEqualTo(2L);
            assertThat(currentPriceOf(outdatedState)).isEqualTo(2_000L);
            assertThat(leadingTeamIdOf(outdatedState)).isEqualTo(f.team(1));
        }

        // Lot is still open and closes cleanly at version 2
        Map<String, Object> liveStillOpen =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotIdOf(liveStillOpen)).isEqualTo(lotId);
        assertThat(lotVersionOf(liveStillOpen)).isEqualTo(2L);

        sold(f.token(), f.id(), lotId, 2L).then().statusCode(200);
    }

    @Test
    @Tag("AC-10")
    @Tag("BR-6")
    void soldRejectsMalformedPayloadWrongTypesAndNonJsonContentType() throws Exception {
        LiveFixture f = standardLiveFixture();
        TwoBidLot lot = openAndPlaceTwoBids(f);
        String lotId = lot.lotId();

        List<String> invalidBodies = List.of(
                "{}",
                "{\"version\":2}",
                "{\"lotId\":null,\"version\":2}",
                "{\"lotId\":\"\",\"version\":2}",
                "{\"lotId\":\"   \",\"version\":2}",
                "{\"lotId\":123,\"version\":2}",
                "{\"lotId\":true,\"version\":2}",
                "{\"lotId\":\"" + lotId + "\"}",
                "{\"lotId\":\"" + lotId + "\",\"version\":null}",
                "{\"lotId\":\"" + lotId + "\",\"version\":-1}",
                "{\"lotId\":\"" + lotId + "\",\"version\":\"2\"}",
                "{\"lotId\":\"" + lotId + "\",\"version\":2.5}",
                "{\"lotId\":\"" + lotId + "\",\"version\":true}",
                "{\"lotId\":\"" + lotId + "\",\"version\":99999999999999999999999999}",
                "{not json",
                "[]",
                "\"string\"",
                "null",
                "42");

        for (String payload : invalidBodies) {
            Response res = given().auth().oauth2(f.token())
                    .contentType("application/json")
                    .body(payload)
                    .post(soldPath(f.id()));
            assertProblem(res, 400, "VALIDATION_FAILED");
        }

        // Empty body -> 400 VALIDATION_FAILED
        assertProblem(
                given().auth().oauth2(f.token()).contentType("application/json").post(soldPath(f.id())),
                400,
                "VALIDATION_FAILED");

        // Wrong / missing Content-Type -> 415 UNSUPPORTED_MEDIA_TYPE
        String validJson = "{\"lotId\":\"" + lotId + "\",\"version\":2}";
        assertProblem(
                given().auth().oauth2(f.token()).contentType("text/plain").body(validJson).post(soldPath(f.id())),
                415,
                "UNSUPPORTED_MEDIA_TYPE");
        assertProblem(
                given().auth().oauth2(f.token()).contentType("application/xml").body("<sold/>").post(soldPath(f.id())),
                415,
                "UNSUPPORTED_MEDIA_TYPE");

        RawResponse noCt = sendRaw(port, "POST", soldPath(f.id()), null, f.token(), validJson);
        assertThat(noCt.statusCode()).isEqualTo(415);
        assertThat(noCt.contentType()).startsWith("application/problem+json");
        assertThat(new Claims(noCt.body()).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        // Open lot untouched
        assertThat(lotIdOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response())))
                .isEqualTo(lotId);
    }

    // ------------------------------------------------------------------ AC-11: Unsold with bids

    @Test
    @Tag("AC-11")
    @Tag("BR-8")
    void unsoldOnLotWithBidsReturns409LotHasBidsWithEmbeddedStateAndKeepsLotOpen() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        long playerId = lotPlayerIdOf(open);

        Map<String, Object> afterBid = assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L));

        Response unsoldRes = unsold(f.token(), f.id(), lotId, 1L);
        Map<String, Object> conflictState = assertConflictWithState(unsoldRes, "LOT_HAS_BIDS");
        assertThat(lotOf(conflictState)).isEqualTo(lotOf(afterBid));
        assertThat(currentPriceOf(conflictState)).isEqualTo(1_000L);
        assertThat(leadingTeamIdOf(conflictState)).isEqualTo(f.team(0));
        assertCounts(conflictState, 6, 1, 0, 0);

        // Lot is still open and can still be sold cleanly
        Map<String, Object> live = stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotIdOf(live)).isEqualTo(lotId);
        assertSoldResponse(
                sold(f.token(), f.id(), lotId, 1L), playerId, f.team(0), 1_000L, 1, 15_000L, 1_000L, 14_000L, 1, 4);
    }

    // ------------------------------------------------------------------ AC-13: squad full

    @Test
    @Tag("AC-13")
    @Tag("BR-3")
    @Tag("BR-5")
    void squadFullSetsMaxBidZeroCanBidFalseAndRejectsBidsWith409SquadFullBeforeBidAboveMaxBid() {
        // AC-13: min 1, max 1, 2 teams, 3 players without base price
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

        // Lot 1: T1 buys first player for 1,000 -> T1 squad is now full (1/1)
        Map<String, Object> lot1 = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lot1Id = lotIdOf(lot1);
        long p1 = lotPlayerIdOf(lot1);
        bid(f.owner(0).accessToken(), f.id(), lot1Id, 0L, 1_000L).then().statusCode(200);
        assertSoldResponse(
                sold(f.token(), f.id(), lot1Id, 1L), p1, f.team(0), 1_000L, 1, 15_000L, 1_000L, 14_000L, 1, 1);

        // Lot 2: T1 shows maxBid = 0, canBid = false; T2 shows maxBid = 15,000, canBid = true
        Map<String, Object> lot2 = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lot2Id = lotIdOf(lot2);
        long p2 = lotPlayerIdOf(lot2);
        assertTeamLiveState(lot2, f.team(0), 14_000L, 1, 1, 0L, false);
        assertTeamLiveState(lot2, f.team(1), 15_000L, 0, 1, 15_000L, true);
        assertCounts(lot2, 1, 1, 1, 0);

        // BR-5 check order: INVALID_BID_AMOUNT fires before SQUAD_FULL when amount is not a valid option
        assertProblem(bid(f.owner(0).accessToken(), f.id(), lot2Id, 0L, 1_200L), 400, "INVALID_BID_AMOUNT");

        // O1 bids valid option 1,000 -> 409 SQUAD_FULL carrying state (NOT BID_ABOVE_MAX_BID)
        Map<String, Object> fullState =
                assertConflictWithState(bid(f.owner(0).accessToken(), f.id(), lot2Id, 0L, 1_000L), "SQUAD_FULL");
        assertThat(lotIdOf(fullState)).isEqualTo(lot2Id);
        assertThat(bidsOf(fullState)).isEmpty();
        assertTeamLiveState(fullState, f.team(0), 14_000L, 1, 1, 0L, false);

        // O2 (not full) can still bid and buy P2
        bid(f.owner(1).accessToken(), f.id(), lot2Id, 0L, 1_000L).then().statusCode(200);
        assertSoldResponse(
                sold(f.token(), f.id(), lot2Id, 1L), p2, f.team(1), 1_000L, 1, 15_000L, 1_000L, 14_000L, 1, 1);

        // Lot 3: both teams full -> both have maxBid = 0, canBid = false, both get 409 SQUAD_FULL
        Map<String, Object> lot3 = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lot3Id = lotIdOf(lot3);
        assertTeamLiveState(lot3, f.team(0), 14_000L, 1, 1, 0L, false);
        assertTeamLiveState(lot3, f.team(1), 14_000L, 1, 1, 0L, false);
        assertConflictWithState(bid(f.owner(0).accessToken(), f.id(), lot3Id, 0L, 1_000L), "SQUAD_FULL");
        assertConflictWithState(bid(f.owner(1).accessToken(), f.id(), lot3Id, 0L, 1_000L), "SQUAD_FULL");
    }

    // ------------------------------------------------------------------ AC-14: sold player locked

    @Test
    @Tag("AC-14")
    @Tag("BR-8")
    void soldPlayerCannotBeEditedPhotographedOrDeletedAndReturns409PlayerLockedWithPlayerStatusSold() {
        LiveFixture f = standardLiveFixture();
        TwoBidLot lot = openAndPlaceTwoBids(f);
        sold(f.token(), f.id(), lot.lotId(), 2L).then().statusCode(200);

        long soldPlayerId = lot.playerId();
        Map<String, Object> before =
                getPlayer(f.token(), f.id(), soldPlayerId).then().statusCode(200).extract().path("$");
        assertThat(before.get("status")).isEqualTo("SOLD");
        long version = ((Number) before.get("version")).longValue();

        // Edit sold player -> 409 PLAYER_LOCKED with playerStatus = "SOLD"
        Map<String, Object> editBody =
                editPlayerBody(validPlayerWithoutPhone("Renamed", "Sold", "ALL_ROUNDER", 2_000L), version);
        Response editRes = putPlayer(f.token(), f.id(), soldPlayerId, editBody);
        assertProblem(editRes, 409, "PLAYER_LOCKED");
        assertThat((String) editRes.path("playerStatus")).isEqualTo("SOLD");

        // Photo upload for sold player -> 409 PLAYER_LOCKED with playerStatus = "SOLD"
        Response photoRes = putPhoto(f.token(), f.id(), soldPlayerId, validSmallJpeg(), "sold.jpg", "image/jpeg");
        assertProblem(photoRes, 409, "PLAYER_LOCKED");
        assertThat((String) photoRes.path("playerStatus")).isEqualTo("SOLD");

        // Delete sold player -> 409 PLAYER_LOCKED with playerStatus = "SOLD"
        Response deleteRes = deletePlayer(f.token(), f.id(), soldPlayerId);
        assertProblem(deleteRes, 409, "PLAYER_LOCKED");
        assertThat((String) deleteRes.path("playerStatus")).isEqualTo("SOLD");

        // Sold player is completely unchanged
        Map<String, Object> after =
                getPlayer(f.token(), f.id(), soldPlayerId).then().statusCode(200).extract().path("$");
        assertThat(after).isEqualTo(before);

        // Another AVAILABLE player can still be edited and photographed while LIVE
        long availableId = f.playerIds().stream().filter(id -> id != soldPlayerId).findFirst().orElseThrow();
        Map<String, Object> avail =
                getPlayer(f.token(), f.id(), availableId).then().statusCode(200).extract().path("$");
        long availVersion = ((Number) avail.get("version")).longValue();
        putPlayer(
                        f.token(),
                        f.id(),
                        availableId,
                        editPlayerBody(validPlayerWithoutPhone("StillEditable", "Star", "BOWLER", 2_000L), availVersion))
                .then()
                .statusCode(200);
        putPhoto(f.token(), f.id(), availableId, validSmallJpeg(), "avail.jpg", "image/jpeg").then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-15: complete keeps sales

    @Test
    @Tag("AC-15")
    @Tag("BR-8")
    @SuppressWarnings("unchecked")
    void completeAfterSaleKeepsSoldPlayerSoldMarksRemainingUnsoldAndKeepsTeamPurseUnchanged() {
        LiveFixture f = standardLiveFixture();
        TwoBidLot lot = openAndPlaceTwoBids(f);
        sold(f.token(), f.id(), lot.lotId(), 2L).then().statusCode(200);

        long soldPlayerId = lot.playerId();
        Map<String, Object> soldBeforeComplete =
                getPlayer(f.token(), f.id(), soldPlayerId).then().statusCode(200).extract().path("$");
        assertThat(soldBeforeComplete.get("status")).isEqualTo("SOLD");

        // Complete auction -> 200 COMPLETED
        Response completedRes = complete(f.token(), f.id());
        completedRes.then().statusCode(200);
        assertThat((String) completedRes.path("status")).isEqualTo("COMPLETED");

        // Sold player stays SOLD with version, soldPrice, soldTeamId, soldAt unchanged
        Map<String, Object> soldAfterComplete =
                getPlayer(f.token(), f.id(), soldPlayerId).then().statusCode(200).extract().path("$");
        assertThat(soldAfterComplete).isEqualTo(soldBeforeComplete);

        // All other 6 players are UNSOLD
        List<Map<String, Object>> soldList =
                listPlayersByStatus(null, f.id(), "SOLD").then().statusCode(200).extract().path("$");
        assertThat(soldList).hasSize(1);
        assertThat(((Number) soldList.get(0).get("id")).longValue()).isEqualTo(soldPlayerId);

        List<Map<String, Object>> unsoldList =
                listPlayersByStatus(null, f.id(), "UNSOLD").then().statusCode(200).extract().path("$");
        assertThat(unsoldList).hasSize(6);
        assertThat((List<?>) listPlayersByStatus(null, f.id(), "AVAILABLE").then().statusCode(200).extract().path("$"))
                .isEmpty();

        // T2 purse unchanged; T1 purse unchanged
        Map<String, Object> t2 = getTeam(f.id(), f.team(1)).then().statusCode(200).extract().path("$");
        assertPurseMap((Map<String, Object>) t2.get("purse"), 15_000L, 2_000L, 13_000L, 1, 4);
        Map<String, Object> t1 = getTeam(f.id(), f.team(0)).then().statusCode(200).extract().path("$");
        assertPurseMap((Map<String, Object>) t1.get("purse"), 15_000L, 0L, 15_000L, 0, 4);

        // GET /live/state reflects COMPLETED with counts.sold=1, counts.unsold=6, T2 remaining=13000/squadSize=1
        Map<String, Object> liveCompleted =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertLiveStateEnvelope(liveCompleted, "COMPLETED");
        assertThat(liveCompleted.get("lot")).isNull();
        assertCounts(liveCompleted, 0, 0, 1, 6);
        assertTeamLiveState(liveCompleted, f.team(0), 15_000L, 0, 4, null, null);
        assertTeamLiveState(liveCompleted, f.team(1), 13_000L, 1, 4, null, null);
    }
}
