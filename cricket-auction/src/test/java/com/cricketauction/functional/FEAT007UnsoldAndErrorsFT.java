package com.cricketauction.functional;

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
import static com.cricketauction.functional.LiveLotTestHelper.unsoldPath;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveLotTestHelper.RawResponse;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-007 AC-7 &amp; AC-8 (and BR-9, BR-10): marking an open lot with no bids UNSOLD, verifying player state
 * and basePrice preservation, duplicate/concurrent unsold handling, wrong lotId / wrong version conflicts with
 * embedded live state, strict JSON validation (400), and Content-Type enforcement (415).
 */
@Tag("FEAT-007")
class FEAT007UnsoldAndErrorsFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-7: Unsold happy path & repeat

    @Test
    @Tag("AC-7")
    @Tag("BR-9")
    void unsoldWithMatchingLotIdAndVersionMarksPlayerUnsoldPreservingBasePriceAndSecondCallReturnsNoOpenLot() {
        // Use players with explicit basePrice 2,000 to verify basePrice is preserved unchanged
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

        Response opened = putUp(f.token(), f.id());
        opened.then().statusCode(201);
        Map<String, Object> openState = stateMap(opened);
        String lotId = lotIdOf(openState);
        long playerId = lotPlayerIdOf(openState);
        long seqAfterOpen = seqOf(openState);

        Map<String, Object> playerBeforeUnsold =
                getPlayer(f.token(), f.id(), playerId).then().statusCode(200).extract().path("$");
        assertThat(playerBeforeUnsold.get("status")).isEqualTo("IN_BIDDING");
        assertThat(((Number) playerBeforeUnsold.get("basePrice")).longValue()).isEqualTo(2_000L);

        Response unsoldRes = given().auth().oauth2(f.token())
                .header("X-Request-Id", "ft-feat007-unsold-1")
                .contentType(ContentType.JSON)
                .body(Map.of("lotId", lotId, "version", 0))
                .post(unsoldPath(f.id()));
        unsoldRes.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat007-unsold-1"));

        Map<String, Object> afterState = stateMap(unsoldRes);
        assertNoOpenLotState(afterState, "LIVE", f, 6, 0, 0, 1);
        assertThat(seqOf(afterState)).isGreaterThan(seqAfterOpen);

        // GET .../players shows player UNSOLD with basePrice and identity fields unchanged
        List<Map<String, Object>> allPlayers =
                listPlayers(f.token(), f.id()).then().statusCode(200).extract().path("$");
        Map<String, Object> unsoldPlayer = allPlayers.stream()
                .filter(p -> ((Number) p.get("id")).longValue() == playerId)
                .findFirst()
                .orElseThrow();
        assertThat(unsoldPlayer.get("status")).isEqualTo("UNSOLD");
        assertThat(((Number) unsoldPlayer.get("basePrice")).longValue()).isEqualTo(2_000L);
        assertThat(unsoldPlayer.get("firstName")).isEqualTo(playerBeforeUnsold.get("firstName"));
        assertThat(unsoldPlayer.get("lastName")).isEqualTo(playerBeforeUnsold.get("lastName"));
        assertThat(unsoldPlayer.get("role")).isEqualTo(playerBeforeUnsold.get("role"));

        assertThat((List<?>) listPlayersByStatus(null, f.id(), "IN_BIDDING").then().statusCode(200).extract().path("$"))
                .isEmpty();
        List<Map<String, Object>> unsoldFiltered =
                listPlayersByStatus(null, f.id(), "UNSOLD").then().statusCode(200).extract().path("$");
        assertThat(unsoldFiltered).hasSize(1);
        assertThat(((Number) unsoldFiltered.get(0).get("id")).longValue()).isEqualTo(playerId);

        // Second unsold with the same lotId -> 409 NO_OPEN_LOT carrying live state
        Response secondUnsold = unsold(f.token(), f.id(), lotId, 0L);
        Map<String, Object> secondState = assertConflictWithState(secondUnsold, "NO_OPEN_LOT");
        assertNoOpenLotState(secondState, "LIVE", f, 6, 0, 0, 1);
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void unsoldPreservesNullBasePriceAndIgnoresUnknownExtraJsonFields() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        long playerId = lotPlayerIdOf(openState);

        Map<String, Object> bodyWithExtra = new LinkedHashMap<>();
        bodyWithExtra.put("lotId", lotId);
        bodyWithExtra.put("version", 0);
        bodyWithExtra.put("reason", "no takers");
        bodyWithExtra.put("unexpected", 42);

        Response res = unsold(f.token(), f.id(), bodyWithExtra);
        res.then().statusCode(200);
        assertNoOpenLotState(stateMap(res), "LIVE", f, 6, 0, 0, 1);

        Map<String, Object> player = getPlayer(f.id(), playerId).then().statusCode(200).extract().path("$");
        assertThat(player.get("status")).isEqualTo("UNSOLD");
        assertThat(player.get("basePrice")).isNull();
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void concurrentUnsoldRequestsSucceedOnceAndRejectDuplicateWithConflictState() throws Exception {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        List<Response> responses =
                together(() -> unsold(f.token(), f.id(), lotId, 0L), () -> unsold(f.token(), f.id(), lotId, 0L));

        List<Response> ok = responses.stream().filter(r -> r.statusCode() == 200).toList();
        List<Response> conflicts = responses.stream().filter(r -> r.statusCode() == 409).toList();
        assertThat(ok).hasSize(1);
        assertThat(conflicts).hasSize(1);

        Response conflict = conflicts.get(0);
        String code = conflict.path("errorCode");
        assertThat(code).isIn("NO_OPEN_LOT", "LOT_CLOSING");
        assertConflictWithState(conflict, code);

        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                6,
                0,
                0,
                1);
    }

    // ------------------------------------------------------------------ AC-8: Unsold conflicts (NO_OPEN_LOT / BID_OUTDATED)

    @Test
    @Tag("AC-8")
    @Tag("BR-9")
    @Tag("BR-10")
    void unsoldWhenNoLotIsOpenReturnsNoOpenLotWithEmbeddedState() {
        LiveFixture f = standardLiveFixture();

        Response res = unsold(f.token(), f.id(), UUID.randomUUID().toString(), 0L);
        Map<String, Object> state = assertConflictWithState(res, "NO_OPEN_LOT");
        assertNoOpenLotState(state, "LIVE", f, 7, 0, 0, 0);
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-9")
    @Tag("BR-10")
    void unsoldWithWrongLotIdReturnsNoOpenLotWithOpenLotStateAndLeavesLotOpen() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String actualLotId = lotIdOf(openState);

        for (String wrongLotId : List.of(UUID.randomUUID().toString(), "L-wrong-id")) {
            Response res = unsold(f.token(), f.id(), wrongLotId, 0L);
            Map<String, Object> conflictState = assertConflictWithState(res, "NO_OPEN_LOT");
            assertThat(lotIdOf(conflictState)).isEqualTo(actualLotId);
            assertCounts(conflictState, 6, 1, 0, 0);
        }

        // Open lot is still open and can still be marked unsold cleanly
        unsold(f.token(), f.id(), actualLotId, 0L).then().statusCode(200);
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-9")
    @Tag("BR-10")
    void unsoldWithMatchingLotIdAndWrongVersionReturnsBidOutdatedWithOpenLotState() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        for (long wrongVersion : List.of(1L, 5L, 999_999L)) {
            Response res = unsold(f.token(), f.id(), lotId, wrongVersion);
            Map<String, Object> conflictState = assertConflictWithState(res, "BID_OUTDATED");
            assertThat(lotIdOf(conflictState)).isEqualTo(lotId);
            assertThat(((Number) lotOf(conflictState).get("version")).longValue()).isEqualTo(0L);
            assertCounts(conflictState, 6, 1, 0, 0);
        }

        // Lot is untouched and still closes cleanly with version 0
        unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-8: Validation (400) & Content-Type (415)

    @Test
    @Tag("AC-8")
    @Tag("BR-9")
    void unsoldRejectsInvalidPayloadAndWrongJsonTypesWith400ValidationFailed() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        List<String> invalidBodies = List.of(
                "{}",
                "{\"version\":0}",
                "{\"lotId\":null,\"version\":0}",
                "{\"lotId\":\"\",\"version\":0}",
                "{\"lotId\":\"   \",\"version\":0}",
                "{\"lotId\":123,\"version\":0}",
                "{\"lotId\":true,\"version\":0}",
                "{\"lotId\":\"" + lotId + "\"}",
                "{\"lotId\":\"" + lotId + "\",\"version\":null}",
                "{\"lotId\":\"" + lotId + "\",\"version\":-1}",
                "{\"lotId\":\"" + lotId + "\",\"version\":\"0\"}",
                "{\"lotId\":\"" + lotId + "\",\"version\":0.5}",
                "{\"lotId\":\"" + lotId + "\",\"version\":true}",
                "{\"lotId\":\"" + lotId + "\",\"version\":99999999999999999999999999}",
                "{not valid json",
                "[]",
                "\"just a string\"",
                "null",
                "42");

        for (String payload : invalidBodies) {
            Response res = given().auth().oauth2(f.token())
                    .contentType("application/json")
                    .body(payload)
                    .post(unsoldPath(f.id()));
            assertProblem(res, 400, "VALIDATION_FAILED");
        }

        // Open lot remains untouched after all invalid requests
        Map<String, Object> liveAfter =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotIdOf(liveAfter)).isEqualTo(lotId);
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-9")
    @Tag("EDGE")
    void unsoldWithEmptyBodyReturns400ValidationFailed() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        Response res = given().auth().oauth2(f.token())
                .contentType("application/json")
                .post(unsoldPath(f.id()));
        assertProblem(res, 400, "VALIDATION_FAILED");

        assertThat(lotIdOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response())))
                .isEqualTo(lotId);
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-9")
    void unsoldWithNonJsonOrMissingContentTypeReturns415UnsupportedMediaType() throws Exception {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        String validJson = "{\"lotId\":\"" + lotId + "\",\"version\":0}";

        // text/plain -> 415 UNSUPPORTED_MEDIA_TYPE
        Response textPlain = given().auth().oauth2(f.token())
                .contentType("text/plain")
                .body(validJson)
                .post(unsoldPath(f.id()));
        assertProblem(textPlain, 415, "UNSUPPORTED_MEDIA_TYPE");

        // application/xml -> 415 UNSUPPORTED_MEDIA_TYPE
        Response xml = given().auth().oauth2(f.token())
                .contentType("application/xml")
                .body("<unsold/>")
                .post(unsoldPath(f.id()));
        assertProblem(xml, 415, "UNSUPPORTED_MEDIA_TYPE");

        // Missing Content-Type header (sent via raw HttpClient) -> 415 UNSUPPORTED_MEDIA_TYPE
        RawResponse noCt = sendRaw(port, "POST", unsoldPath(f.id()), null, f.token(), validJson);
        assertThat(noCt.statusCode()).isEqualTo(415);
        assertThat(noCt.contentType()).startsWith("application/problem+json");
        assertThat(new Claims(noCt.body()).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        // Lot is still open
        assertThat(lotIdOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response())))
                .isEqualTo(lotId);
    }
}
