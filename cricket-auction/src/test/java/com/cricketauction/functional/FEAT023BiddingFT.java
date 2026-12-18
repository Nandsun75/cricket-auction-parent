package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.slab;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAcceptedEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAlreadyLeadingEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidEntry;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertTeamLiveState;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidOptionsOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsPath;
import static com.cricketauction.functional.LiveBiddingTestHelper.currentPriceOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.currentRaiseOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.leadingTeamIdOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.liveStateProjection;
import static com.cricketauction.functional.LiveBiddingTestHelper.lotVersionOf;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoFullPhones;
import static com.cricketauction.functional.LiveLotTestHelper.customLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.sendRaw;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.withoutViewers;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-023 AC-1, AC-2, AC-3, AC-5, AC-6, AC-17 (and BR-1..BR-5): placing bids (opening bid, raise options,
 * already-leading idempotency &amp; double-tap replay, invalid amounts &amp; strict JSON validation / 415,
 * maxBid enforcement &amp; exact boundary, and bid slabs with dynamic {@code canBid} recomputation).
 */
@Tag("FEAT-023")
class FEAT023BiddingFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1 & AC-2: first bid & raise options

    @Test
    @Tag("AC-1")
    @Tag("AC-2")
    @Tag("BR-2")
    @Tag("BR-4")
    void firstBidAndRaiseOptionsUpdateLotStateSeqBidsAndMatchPublicLiveState() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        long seqAfterOpen = seqOf(openState);

        // AC-1: O1 bids opening price 1,000 with version 0
        Instant beforeBid1 = Instant.now();
        Response r1 = given().auth().oauth2(f.owner(0).accessToken())
                .header("X-Request-Id", "ft-feat023-bid-1")
                .contentType(ContentType.JSON)
                .body(Map.of("lotId", lotId, "version", 0, "amount", 1_000L))
                .post(bidsPath(f.id()));
        Instant afterBid1 = Instant.now();

        r1.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat023-bid-1"));
        assertNoFullPhones(r1, f);
        Map<String, Object> b1 = assertBidAcceptedEnvelope(r1);
        assertThat(seqOf(b1)).isGreaterThan(seqAfterOpen);
        assertThat(currentPriceOf(b1)).isEqualTo(1_000L);
        assertThat(leadingTeamIdOf(b1)).isEqualTo(f.team(0));
        assertThat(lotVersionOf(b1)).isEqualTo(1L);
        assertThat(currentRaiseOf(b1)).isEqualTo(500L);
        assertThat(bidOptionsOf(b1)).isEqualTo(List.of(1_500L, 2_000L, 3_000L));
        assertThat(bidsOf(b1)).hasSize(1);
        assertBidEntry(bidsOf(b1).get(0), 1, f.team(0), 1_000L);
        Instant bid1At = Instant.parse((String) bidsOf(b1).get(0).get("at"));
        assertThat(bid1At).isBetween(beforeBid1.minusSeconds(2), afterBid1.plusSeconds(2));
        assertTeamLiveState(b1, f.team(0), 15_000L, 0, 4, 13_000L, true);
        assertTeamLiveState(b1, f.team(1), 15_000L, 0, 4, 13_000L, true);
        assertCounts(b1, 6, 1, 0, 0);

        // Public GET /live/state matches the bid response state
        Map<String, Object> liveAfterBid1 =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(withoutViewers(liveAfterBid1)).isEqualTo(liveStateProjection(b1));

        // AC-2: O2 bids 3,000 (+4 raises option) with version 1
        Response r2 = bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 3_000L);
        Map<String, Object> b2 = assertBidAcceptedEnvelope(r2);
        assertThat(seqOf(b2)).isGreaterThan(seqOf(b1));
        assertThat(currentPriceOf(b2)).isEqualTo(3_000L);
        assertThat(leadingTeamIdOf(b2)).isEqualTo(f.team(1));
        assertThat(lotVersionOf(b2)).isEqualTo(2L);
        assertThat(currentRaiseOf(b2)).isEqualTo(500L);
        assertThat(bidOptionsOf(b2)).isEqualTo(List.of(3_500L, 4_000L, 5_000L));
        assertThat(bidsOf(b2)).hasSize(2);
        assertBidEntry(bidsOf(b2).get(0), 1, f.team(0), 1_000L);
        assertBidEntry(bidsOf(b2).get(1), 2, f.team(1), 3_000L);
        assertCounts(b2, 6, 1, 0, 0);

        // Public GET /live/state matches b2
        Map<String, Object> liveAfterBid2 =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(withoutViewers(liveAfterBid2)).isEqualTo(liveStateProjection(b2));
    }

    @Test
    @Tag("AC-1")
    @Tag("AC-2")
    @Tag("BR-2")
    @Tag("EDGE")
    void openingBidMayPickPlusOneOrPlusThreeRaiseOptionsAndIgnoresUnknownExtraFields() {
        // Opening with +3 raises option (2,500) and extra JSON fields
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        Map<String, Object> bodyWithExtra = new LinkedHashMap<>();
        bodyWithExtra.put("lotId", lotId);
        bodyWithExtra.put("version", 0);
        bodyWithExtra.put("amount", 2_500L);
        bodyWithExtra.put("extraField", "ignored");

        Response r1 = bid(f.owner(0).accessToken(), f.id(), bodyWithExtra);
        Map<String, Object> b1 = assertBidAcceptedEnvelope(r1);
        assertThat(currentPriceOf(b1)).isEqualTo(2_500L);
        assertThat(leadingTeamIdOf(b1)).isEqualTo(f.team(0));
        assertThat(lotVersionOf(b1)).isEqualTo(1L);
        assertThat(bidOptionsOf(b1)).isEqualTo(List.of(3_000L, 3_500L, 4_500L));

        // Second bid picks +2 raises option (3,500)
        Response r2 = bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 3_500L);
        Map<String, Object> b2 = assertBidAcceptedEnvelope(r2);
        assertThat(currentPriceOf(b2)).isEqualTo(3_500L);
        assertThat(leadingTeamIdOf(b2)).isEqualTo(f.team(1));
        assertThat(lotVersionOf(b2)).isEqualTo(2L);
        assertThat(bidOptionsOf(b2)).isEqualTo(List.of(4_000L, 4_500L, 5_500L));
    }

    // ------------------------------------------------------------------ AC-3: already leading & double tap

    @Test
    @Tag("AC-3")
    @Tag("BR-3")
    @Tag("BR-5")
    void alreadyLeadingReturns200UnchangedForBothNextOptionAndExactDoubleTapReplay() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        // O1 sends accepted opening request { lotId, version: 0, amount: 1000 }
        Response firstO1 = bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L);
        Map<String, Object> stateAfterO1 = assertBidAcceptedEnvelope(firstO1);
        long seqAfterO1 = seqOf(stateAfterO1);

        // AC-3 part 2: O1 sends the EXACT same accepted request twice -> second is 200 ALREADY_LEADING, unchanged
        Response replayO1 = bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L);
        Map<String, Object> ignoredReplay = assertBidAlreadyLeadingEnvelope(replayO1);
        assertThat(liveStateProjection(ignoredReplay)).isEqualTo(liveStateProjection(stateAfterO1));
        assertThat(seqOf(ignoredReplay)).isEqualTo(seqAfterO1);
        assertThat(lotVersionOf(ignoredReplay)).isEqualTo(1L);
        assertThat(bidsOf(ignoredReplay)).hasSize(1);

        // O2 raises to 3,000 -> accepted (version 2)
        Response o2Raise = bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 3_000L);
        Map<String, Object> stateAfterO2 = assertBidAcceptedEnvelope(o2Raise);
        long seqAfterO2 = seqOf(stateAfterO2);

        // AC-3 part 1: O2 bids again with current version (2) and next option (3,500) -> 200 ALREADY_LEADING, unchanged
        Response o2Again = bid(f.owner(1).accessToken(), f.id(), lotId, 2L, 3_500L);
        Map<String, Object> ignoredNext = assertBidAlreadyLeadingEnvelope(o2Again);
        assertThat(liveStateProjection(ignoredNext)).isEqualTo(liveStateProjection(stateAfterO2));
        assertThat(seqOf(ignoredNext)).isEqualTo(seqAfterO2);
        assertThat(lotVersionOf(ignoredNext)).isEqualTo(2L);
        assertThat(currentPriceOf(ignoredNext)).isEqualTo(3_000L);
        assertThat(leadingTeamIdOf(ignoredNext)).isEqualTo(f.team(1));
        assertThat(bidsOf(ignoredNext)).hasSize(2);

        // O2 exact double-tap replay of { lotId, version: 1, amount: 3000 } -> 200 ALREADY_LEADING, unchanged
        Response o2Replay = bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 3_000L);
        Map<String, Object> ignoredO2Replay = assertBidAlreadyLeadingEnvelope(o2Replay);
        assertThat(liveStateProjection(ignoredO2Replay)).isEqualTo(liveStateProjection(stateAfterO2));

        // Lot in live/state is completely unchanged
        Map<String, Object> liveRead =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(withoutViewers(liveRead)).isEqualTo(liveStateProjection(stateAfterO2));
    }

    // ------------------------------------------------------------------ AC-5: invalid amount, validation & 415

    @Test
    @Tag("AC-5")
    @Tag("BR-1")
    @Tag("BR-2")
    void invalidBidAmountsReturn400InvalidBidAmountIncludingZeroNegativeOffGridAndEarlierOption() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        // Before any bid: options are [1000, 1500, 2500]. Test 1200, 0, -500, 500, 2000 (+2 not in opening options), 3000, 1B
        for (long badAmount : List.of(1_200L, 0L, -500L, 500L, 999L, 2_000L, 3_000L, 1_000_000_000L)) {
            Response res = bid(f.owner(0).accessToken(), f.id(), lotId, 0L, badAmount);
            assertProblem(res, 400, "INVALID_BID_AMOUNT");
        }

        // Lot untouched at version 0, no bids
        Map<String, Object> afterOpenRejects =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotVersionOf(afterOpenRejects)).isEqualTo(0L);
        assertThat(bidsOf(afterOpenRejects)).isEmpty();

        // O1 bids 1,000 -> version 1, options now [1500, 2000, 3000]
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);

        // O2 tries an option of an earlier state (1,000), a skipped option (2,500), off-grid (1,200), 0, and -500 with current version 1
        for (long badAmount : List.of(1_000L, 1_200L, 2_500L, 3_500L, 0L, -500L)) {
            Response res = bid(f.owner(1).accessToken(), f.id(), lotId, 1L, badAmount);
            assertProblem(res, 400, "INVALID_BID_AMOUNT");
        }

        // Lot still at version 1 with O1 leading
        Map<String, Object> liveAfter =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotVersionOf(liveAfter)).isEqualTo(1L);
        assertThat(leadingTeamIdOf(liveAfter)).isEqualTo(f.team(0));
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-1")
    void malformedBidPayloadAndWrongJsonTypesReturn400ValidationFailed() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        List<String> invalidBodies = List.of(
                "{}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":null}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":\"1000\"}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":1000.5}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":true}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":99999999999999999999999999}",
                "{\"version\":0,\"amount\":1000}",
                "{\"lotId\":null,\"version\":0,\"amount\":1000}",
                "{\"lotId\":\"\",\"version\":0,\"amount\":1000}",
                "{\"lotId\":\"   \",\"version\":0,\"amount\":1000}",
                "{\"lotId\":123,\"version\":0,\"amount\":1000}",
                "{\"lotId\":true,\"version\":0,\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"version\":null,\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"version\":-1,\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"version\":\"0\",\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0.5,\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"version\":true,\"amount\":1000}",
                "{\"lotId\":\"" + lotId + "\",\"version\":99999999999999999999999999,\"amount\":1000}",
                "{not valid json",
                "[]",
                "\"string\"",
                "null",
                "42");

        for (String payload : invalidBodies) {
            Response res = given().auth().oauth2(f.owner(0).accessToken())
                    .contentType("application/json")
                    .body(payload)
                    .post(bidsPath(f.id()));
            assertProblem(res, 400, "VALIDATION_FAILED");
        }

        // Empty body -> 400 VALIDATION_FAILED
        Response emptyBody = given().auth().oauth2(f.owner(0).accessToken())
                .contentType("application/json")
                .post(bidsPath(f.id()));
        assertProblem(emptyBody, 400, "VALIDATION_FAILED");

        // Lot remains untouched
        Map<String, Object> liveAfter =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotVersionOf(liveAfter)).isEqualTo(0L);
        assertThat(bidsOf(liveAfter)).isEmpty();
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-1")
    void bidWithNonJsonOrMissingContentTypeReturns415UnsupportedMediaType() throws Exception {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        String validJson = "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":1000}";

        Response textPlain = given().auth().oauth2(f.owner(0).accessToken())
                .contentType("text/plain")
                .body(validJson)
                .post(bidsPath(f.id()));
        assertProblem(textPlain, 415, "UNSUPPORTED_MEDIA_TYPE");

        Response xml = given().auth().oauth2(f.owner(0).accessToken())
                .contentType("application/xml")
                .body("<bid/>")
                .post(bidsPath(f.id()));
        assertProblem(xml, 415, "UNSUPPORTED_MEDIA_TYPE");

        RawResponse noCt = sendRaw(port, "POST", bidsPath(f.id()), null, f.owner(0).accessToken(), validJson);
        assertThat(noCt.statusCode()).isEqualTo(415);
        assertThat(noCt.contentType()).startsWith("application/problem+json");
        assertThat(new Claims(noCt.body()).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        // Lot untouched
        Map<String, Object> liveAfter =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotVersionOf(liveAfter)).isEqualTo(0L);
    }

    // ------------------------------------------------------------------ AC-6: above max bid & exact maxBid boundary

    @Test
    @Tag("AC-6")
    @Tag("BR-2")
    @Tag("BR-5")
    void bidAboveMaxBidReturns409WithMaxBidAndStateWhileBidUpToExactMaxBidSucceeds() {
        // AC-6: 7 players with base 5,000, budget 16,000, minBid 500, inc 500, min 3, max 4 -> maxBid = 6,000
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                16_000L,
                500L,
                500L,
                null,
                3,
                4,
                2,
                Collections.nCopies(7, 5_000L));

        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        assertThat(bidOptionsOf(openState)).isEqualTo(List.of(5_000L, 5_500L, 6_500L));
        assertTeamLiveState(openState, f.team(0), 16_000L, 0, 4, 6_000L, true);
        assertTeamLiveState(openState, f.team(1), 16_000L, 0, 4, 6_000L, true);

        // O1 bids 5,000 -> 200 (options now [5500, 6000, 7000])
        Map<String, Object> b1 = assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 5_000L));
        assertThat(bidOptionsOf(b1)).isEqualTo(List.of(5_500L, 6_000L, 7_000L));
        assertTeamLiveState(b1, f.team(0), 16_000L, 0, 4, 6_000L, true);
        assertTeamLiveState(b1, f.team(1), 16_000L, 0, 4, 6_000L, true);

        // O2 bids 7,000 -> 409 BID_ABOVE_MAX_BID with maxBid = 6000 and embedded state
        Response overCap = bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 7_000L);
        Map<String, Object> overCapState = assertConflictWithState(overCap, "BID_ABOVE_MAX_BID");
        assertThat(((Number) overCap.path("maxBid")).longValue()).isEqualTo(6_000L);
        assertThat(lotVersionOf(overCapState)).isEqualTo(1L);
        assertThat(currentPriceOf(overCapState)).isEqualTo(5_000L);
        assertThat(leadingTeamIdOf(overCapState)).isEqualTo(f.team(0));

        // O2 bids 5,500 -> 200 (options now [6000, 6500, 7500])
        Map<String, Object> b2 = assertBidAcceptedEnvelope(bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 5_500L));
        assertThat(currentPriceOf(b2)).isEqualTo(5_500L);
        assertThat(leadingTeamIdOf(b2)).isEqualTo(f.team(1));
        assertThat(lotVersionOf(b2)).isEqualTo(2L);
        assertThat(bidOptionsOf(b2)).isEqualTo(List.of(6_000L, 6_500L, 7_500L));
        assertTeamLiveState(b2, f.team(0), 16_000L, 0, 4, 6_000L, true);
        assertTeamLiveState(b2, f.team(1), 16_000L, 0, 4, 6_000L, true);

        // Boundary: O1 bids exact maxBid (6,000) -> 200; now bidOptions[0] = 6,500 > 6,000 so canBid flips false
        Map<String, Object> b3 = assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 2L, 6_000L));
        assertThat(currentPriceOf(b3)).isEqualTo(6_000L);
        assertThat(leadingTeamIdOf(b3)).isEqualTo(f.team(0));
        assertThat(lotVersionOf(b3)).isEqualTo(3L);
        assertThat(bidOptionsOf(b3)).isEqualTo(List.of(6_500L, 7_000L, 8_000L));
        assertTeamLiveState(b3, f.team(0), 16_000L, 0, 4, 6_000L, false);
        assertTeamLiveState(b3, f.team(1), 16_000L, 0, 4, 6_000L, false);

        // O2 tries 6,500 (lowest option, above maxBid) -> 409 BID_ABOVE_MAX_BID with maxBid = 6,000
        Response overAfterCap = bid(f.owner(1).accessToken(), f.id(), lotId, 3L, 6_500L);
        Map<String, Object> overAfterCapState = assertConflictWithState(overAfterCap, "BID_ABOVE_MAX_BID");
        assertThat(((Number) overAfterCap.path("maxBid")).longValue()).isEqualTo(6_000L);
        assertThat(lotVersionOf(overAfterCapState)).isEqualTo(3L);
    }

    // ------------------------------------------------------------------ AC-17: bid slabs & dynamic canBid

    @Test
    @Tag("AC-17")
    @Tag("BR-2")
    @Tag("BR-4")
    void bidSlabsUpdateCurrentRaiseAndBidOptionsAndFlipCanBidFalseWhileMaxBidStaysFixed() {
        // AC-17: budget 20,000, minBid 1,000, bidIncrement 500,
        // bidSlabs = [{5000 -> 1000}, {10000 -> 5000}], min 3, max 4, 7 players without base price -> maxBid = 18,000
        LiveFixture f = customLiveFixture(
                freshAuctioneer(),
                20_000L,
                1_000L,
                500L,
                List.of(slab(5_000L, 1_000L), slab(10_000L, 5_000L)),
                3,
                4,
                2,
                Collections.nCopies(7, null));

        // A puts up P -> currentRaise = 500, bidOptions = [1000, 1500, 2500]
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        assertThat(currentRaiseOf(open)).isEqualTo(500L);
        assertThat(bidOptionsOf(open)).isEqualTo(List.of(1_000L, 1_500L, 2_500L));
        assertTeamLiveState(open, f.team(0), 20_000L, 0, 4, 18_000L, true);
        assertTeamLiveState(open, f.team(1), 20_000L, 0, 4, 18_000L, true);

        // O1 bids 2,500 -> bidOptions = [3000, 3500, 4500]
        Map<String, Object> s1 = assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 2_500L));
        assertThat(currentRaiseOf(s1)).isEqualTo(500L);
        assertThat(bidOptionsOf(s1)).isEqualTo(List.of(3_000L, 3_500L, 4_500L));

        // O2 bids 4,500 -> bidOptions = [5000, 5500, 6500]
        Map<String, Object> s2 = assertBidAcceptedEnvelope(bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 4_500L));
        assertThat(currentRaiseOf(s2)).isEqualTo(500L);
        assertThat(bidOptionsOf(s2)).isEqualTo(List.of(5_000L, 5_500L, 6_500L));

        // O1 bids 5,000 (enters slab 1) -> currentRaise = 1000, bidOptions = [6000, 7000, 9000]
        Map<String, Object> s3 = assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 2L, 5_000L));
        assertThat(currentRaiseOf(s3)).isEqualTo(1_000L);
        assertThat(bidOptionsOf(s3)).isEqualTo(List.of(6_000L, 7_000L, 9_000L));

        // O2 bids 9,000 -> currentRaise = 1000, bidOptions = [10000, 11000, 13000]
        Map<String, Object> s4 = assertBidAcceptedEnvelope(bid(f.owner(1).accessToken(), f.id(), lotId, 3L, 9_000L));
        assertThat(currentRaiseOf(s4)).isEqualTo(1_000L);
        assertThat(bidOptionsOf(s4)).isEqualTo(List.of(10_000L, 11_000L, 13_000L));

        // O1 bids 10,000 (enters slab 2) -> currentRaise = 5000, bidOptions = [15000, 20000, 30000], both canBid = true
        Map<String, Object> s5 = assertBidAcceptedEnvelope(bid(f.owner(0).accessToken(), f.id(), lotId, 4L, 10_000L));
        assertThat(currentRaiseOf(s5)).isEqualTo(5_000L);
        assertThat(bidOptionsOf(s5)).isEqualTo(List.of(15_000L, 20_000L, 30_000L));
        assertTeamLiveState(s5, f.team(0), 20_000L, 0, 4, 18_000L, true);
        assertTeamLiveState(s5, f.team(1), 20_000L, 0, 4, 18_000L, true);

        // O2 bids 15,000 -> bidOptions = [20000, 25000, 35000], both canBid = false while maxBid stays 18,000
        Map<String, Object> s6 = assertBidAcceptedEnvelope(bid(f.owner(1).accessToken(), f.id(), lotId, 5L, 15_000L));
        assertThat(currentRaiseOf(s6)).isEqualTo(5_000L);
        assertThat(bidOptionsOf(s6)).isEqualTo(List.of(20_000L, 25_000L, 35_000L));
        assertTeamLiveState(s6, f.team(0), 20_000L, 0, 4, 18_000L, false);
        assertTeamLiveState(s6, f.team(1), 20_000L, 0, 4, 18_000L, false);
        assertThat(bidsOf(s6)).hasSize(6);

        // Public GET /live/state also shows canBid = false and maxBid = 18,000
        Map<String, Object> liveAfterS6 =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertTeamLiveState(liveAfterS6, f.team(0), 20_000L, 0, 4, 18_000L, false);
        assertTeamLiveState(liveAfterS6, f.team(1), 20_000L, 0, 4, 18_000L, false);

        // O1 bidding 20,000 -> 409 BID_ABOVE_MAX_BID with maxBid = 18,000 and embedded state
        Response tooHigh = bid(f.owner(0).accessToken(), f.id(), lotId, 6L, 20_000L);
        Map<String, Object> conflictState = assertConflictWithState(tooHigh, "BID_ABOVE_MAX_BID");
        assertThat(((Number) tooHigh.path("maxBid")).longValue()).isEqualTo(18_000L);
        assertThat(lotOf(conflictState)).isEqualTo(lotOf(s6));
    }
}
