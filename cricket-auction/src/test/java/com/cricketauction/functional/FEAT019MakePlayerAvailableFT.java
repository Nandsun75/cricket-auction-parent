package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertSoldResponse;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_BUDGET;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MAX_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_TEAM_COUNT;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoFullPhones;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.assertOpenLotBeforeBids;
import static com.cricketauction.functional.LiveLotTestHelper.customLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardCompletedFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.LiveStreamTestHelper.assertEventNameAndSeq;
import static com.cricketauction.functional.LiveStreamTestHelper.assertLotOpenedEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertNoFullPhonesInRaw;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.assertUnsoldEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.playerPath;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import com.cricketauction.functional.LiveStreamTestHelper.SseEvent;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-019 (Make unsold players available) black-box functional tests covering AC-1..AC-8 and BR-1..BR-5:
 * returning an UNSOLD player to AVAILABLE, live-state count consistency and status filtering, re-entry into
 * the random put-up pool and max-bid reserve pool, sale after re-entry, edit lock before and edit freedom
 * after make-available, rejection of AVAILABLE/IN_BIDDING/SOLD players and DRAFT/COMPLETED auctions, auth
 * and BR-5 check order, sequential and concurrent double calls, and SSE {@code player-available} events.
 */
@Tag("FEAT-019")
class FEAT019MakePlayerAvailableFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ shared FEAT-019 HTTP helpers

    static String makeAvailablePath(String auctionId, Object playerId) {
        return playerPath(auctionId, playerId) + "/make-available";
    }

    /** POST .../players/{playerId}/make-available with no body; {@code null} token sends no Authorization header. */
    static Response makeAvailable(String token, String auctionId, Object playerId) {
        return authed(token).post(makeAvailablePath(auctionId, playerId));
    }

    /** Puts up one player and immediately marks that lot UNSOLD, returning the player's id. */
    static long putUpAndMarkUnsold(LiveFixture f) {
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        long playerId = lotPlayerIdOf(open);
        unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
        return playerId;
    }

    private static List<Long> playerIdsInList(Response response) {
        response.then().statusCode(200);
        List<Map<String, Object>> items = response.path("$");
        return items.stream().map(m -> ((Number) m.get("id")).longValue()).toList();
    }

    // ------------------------------------------------------------------ AC-1: happy path, fields, counts, filters

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("BR-3")
    void makeAvailableUpdatesStatusVersionUpdatedAtPreservesFieldsAndUpdatesLiveStateAndFilters() {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);

        Map<String, Object> before = getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$");
        assertThat(before.get("status")).isEqualTo("UNSOLD");
        long versionBefore = ((Number) before.get("version")).longValue();
        Instant createdAtBefore = Instant.parse((String) before.get("createdAt"));
        Instant updatedAtBefore = Instant.parse((String) before.get("updatedAt"));

        Map<String, Object> stateBefore =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertCounts(stateBefore, 6, 0, 0, 1);
        long seqBefore = seqOf(stateBefore);

        sleepMillis(50);

        String reqId = "ft-feat019-ac1-happy";
        Response res = authed(f.token())
                .header("X-Request-Id", reqId)
                .post(makeAvailablePath(f.id(), p));

        res.then().statusCode(200).header("X-Request-Id", equalTo(reqId));
        Map<String, Object> after = res.path("$");
        assertThat(((Number) after.get("id")).longValue()).isEqualTo(p);
        assertThat(after.get("auctionId")).isEqualTo(f.id());
        assertThat(after.get("status")).isEqualTo("AVAILABLE");
        assertThat(((Number) after.get("version")).longValue()).isEqualTo(versionBefore + 1);
        assertThat(after.get("firstName")).isEqualTo(before.get("firstName"));
        assertThat(after.get("lastName")).isEqualTo(before.get("lastName"));
        assertThat(after.get("role")).isEqualTo(before.get("role"));
        assertThat(after.get("basePrice")).isEqualTo(before.get("basePrice"));
        assertThat(after.get("photoUrl")).isEqualTo(before.get("photoUrl"));
        assertThat(after.get("phone")).isEqualTo(before.get("phone"));
        assertThat(Instant.parse((String) after.get("createdAt"))).isEqualTo(createdAtBefore);
        assertThat(Instant.parse((String) after.get("updatedAt"))).isAfter(updatedAtBefore);
        assertThat(after).doesNotContainKeys("soldPrice", "soldTeamId", "soldAt");

        // GET .../players/{P} matches the 200 response exactly
        Map<String, Object> fetched = getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$");
        assertThat(fetched).isEqualTo(after);

        // Immediately consistent GET /live/state: unsold -1, available +1, seq incremented
        Map<String, Object> stateAfter =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertNoOpenLotState(stateAfter, "LIVE", f, 7, 0, 0, 0);
        assertThat(seqOf(stateAfter)).isEqualTo(seqBefore + 1);

        // Player list filters reflect the new status
        List<Long> availableIds = playerIdsInList(listPlayersByStatus(null, f.id(), "AVAILABLE"));
        List<Long> unsoldIds = playerIdsInList(listPlayersByStatus(null, f.id(), "UNSOLD"));
        assertThat(availableIds).hasSize(7).contains(p);
        assertThat(unsoldIds).isEmpty();
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-3")
    void makeAvailablePreservesNonNullBasePricePhotoUrlAndOwnerVisiblePhone() {
        LiveFixture f = standardDraftFixture();
        byte[] jpeg = validSmallJpeg();
        Map<Long, String> phonesByPlayer = new LinkedHashMap<>();

        // Give every player a distinct phone, non-null basePrice=2,500, and photo before starting
        for (long pid : f.playerIds()) {
            Map<String, Object> current =
                    getPlayer(f.token(), f.id(), pid).then().statusCode(200).extract().path("$");
            String phone = freshPhone();
            phonesByPlayer.put(pid, phone);
            Map<String, Object> edit = new LinkedHashMap<>();
            edit.put("firstName", current.get("firstName"));
            edit.put("lastName", current.get("lastName"));
            edit.put("role", current.get("role"));
            edit.put("phone", phone);
            edit.put("basePrice", 2_500L);
            edit.put("version", ((Number) current.get("version")).longValue());
            putPlayer(f.token(), f.id(), pid, edit).then().statusCode(200);
            putPhoto(f.token(), f.id(), pid, jpeg, "player.jpg", "image/jpeg").then().statusCode(200);
        }

        start(f.token(), f.id()).then().statusCode(200);
        long p = putUpAndMarkUnsold(f);

        Map<String, Object> before = getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$");
        long versionBefore = ((Number) before.get("version")).longValue();
        String expectedPhone = phonesByPlayer.get(p);
        String expectedPhotoUrl = "/api/v1/auctions/" + f.id() + "/players/" + p + "/photo";

        Response res = makeAvailable(f.token(), f.id(), p);
        res.then().statusCode(200);
        Map<String, Object> after = res.path("$");
        assertThat(after.get("status")).isEqualTo("AVAILABLE");
        assertThat(((Number) after.get("version")).longValue()).isEqualTo(versionBefore + 1);
        assertThat(((Number) after.get("basePrice")).longValue()).isEqualTo(2_500L);
        assertThat(after.get("phone")).isEqualTo(expectedPhone);
        assertThat(after.get("photoUrl")).isEqualTo(expectedPhotoUrl);
        assertThat(after.get("firstName")).isEqualTo(before.get("firstName"));
        assertThat(after.get("lastName")).isEqualTo(before.get("lastName"));
        assertThat(after.get("role")).isEqualTo(before.get("role"));

        // Public live state never leaks phones
        Response liveRes = getLiveState(null, f.id());
        liveRes.then().statusCode(200);
        assertNoFullPhones(liveRes, f);
        assertThat(liveRes.asString()).doesNotContain(expectedPhone);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("EDGE")
    void makeAvailableIgnoresRequestBodyAndContentType() {
        LiveFixture f = standardLiveFixture();
        long p1 = putUpAndMarkUnsold(f);
        long p2 = putUpAndMarkUnsold(f);

        // JSON body with extraneous/conflicting fields is ignored
        Response withJson = authed(f.token())
                .contentType(ContentType.JSON)
                .body(Map.of("status", "SOLD", "basePrice", 99_000L, "version", 999, "extra", "ignored"))
                .post(makeAvailablePath(f.id(), p1));
        withJson.then()
                .statusCode(200)
                .body("id", equalTo((int) p1))
                .body("status", equalTo("AVAILABLE"))
                .body("basePrice", equalTo(null));

        // text/plain non-JSON body is also ignored
        Response withText = authed(f.token())
                .contentType("text/plain")
                .body("arbitrary non-json body")
                .post(makeAvailablePath(f.id(), p2));
        withText.then()
                .statusCode(200)
                .body("id", equalTo((int) p2))
                .body("status", equalTo("AVAILABLE"));

        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                7,
                0,
                0,
                0);
    }

    // ------------------------------------------------------------------ AC-2 & BR-4: back in the pool & max-bid

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    void afterSixUnsoldLotsMakingOneAvailableReturnsItToPoolWithSeventhAndAllowsSale() {
        LiveFixture f = standardLiveFixture();

        Set<Long> unsoldIds = new LinkedHashSet<>();
        for (int i = 0; i < 6; i++) {
            unsoldIds.add(putUpAndMarkUnsold(f));
        }
        assertThat(unsoldIds).hasSize(6);

        long seventhId = f.playerIds().stream()
                .filter(id -> !unsoldIds.contains(id))
                .findFirst()
                .orElseThrow();
        long p = unsoldIds.iterator().next();

        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                1,
                0,
                0,
                6);

        // Make P available -> pool is now strictly {P, seventhId}
        makeAvailable(f.token(), f.id(), p).then().statusCode(200).body("status", equalTo("AVAILABLE"));
        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                2,
                0,
                0,
                5);

        Set<Long> expectedPool = Set.of(p, seventhId);
        Set<Long> pickedNextTwo = new LinkedHashSet<>();

        for (int i = 0; i < 2; i++) {
            Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(open);
            long pickedId = lotPlayerIdOf(open);
            assertThat(pickedId).isIn(expectedPool);
            pickedNextTwo.add(pickedId);

            if (pickedId == p) {
                // Bid on P and sell P to T2 (FEAT-023)
                bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);
                bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 1_500L).then().statusCode(200);
                Response soldRes = sold(f.token(), f.id(), lotId, 2L);
                assertSoldResponse(soldRes, p, f.team(1), 1_500L, 2, 15_000L, 1_500L, 13_500L, 1, 4);
            } else {
                unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
            }
        }

        assertThat(pickedNextTwo).containsExactlyInAnyOrder(p, seventhId);

        // Verify P is SOLD to T2 and shows in ?soldTeamId=T2
        getPlayer(f.token(), f.id(), p)
                .then()
                .statusCode(200)
                .body("status", equalTo("SOLD"))
                .body("soldTeamId", equalTo((int) f.team(1)))
                .body("soldPrice", equalTo(1_500));
        assertThat(playerIdsInList(listPlayersBySoldTeamId(null, f.id(), f.team(1)))).containsExactly(p);

        // Remaining 6 players are UNSOLD -> next put-up fails with 409 NO_AVAILABLE_PLAYERS
        assertProblem(putUp(f.token(), f.id()), 409, "NO_AVAILABLE_PLAYERS");
        assertCounts(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                0,
                0,
                1,
                6);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    void madeAvailablePlayersCountBackInMaxBidReservePoolOfNextLots() {
        // budget 15,000, minBid 1,000, inc 500, min 3, max 4 (k = 2), 7 players each with basePrice = 3,000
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

        // Put up 6 lots and mark all 6 UNSOLD -> 1 AVAILABLE (3,000), 6 UNSOLD (3,000 each)
        List<Long> unsoldIds = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            unsoldIds.add(putUpAndMarkUnsold(f));
        }

        // Make 1 unsold player available -> 2 AVAILABLE (3,000 each), 5 UNSOLD
        makeAvailable(f.token(), f.id(), unsoldIds.get(0)).then().statusCode(200);

        // Put up next lot: 1 AVAILABLE remains at 3,000 (not 0!), so reserve = 3,000 + 1,000(minBid) = 4,000 -> maxBid = 11,000
        Map<String, Object> oneInPoolState =
                stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        assertOpenLotBeforeBids(
                oneInPoolState,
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
        unsold(f.token(), f.id(), lotIdOf(oneInPoolState), 0L).then().statusCode(200);

        // Now 1 AVAILABLE, 6 UNSOLD -> make 2 unsold players available -> 3 AVAILABLE (3,000 each), 4 UNSOLD
        makeAvailable(f.token(), f.id(), unsoldIds.get(1)).then().statusCode(200);
        makeAvailable(f.token(), f.id(), unsoldIds.get(2)).then().statusCode(200);

        // Put up next lot: 2 AVAILABLE remain at 3,000 -> reserve = 3,000 + 3,000 = 6,000 -> maxBid = 9,000
        Map<String, Object> twoInPoolState =
                stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        assertOpenLotBeforeBids(
                twoInPoolState,
                3_000L,
                List.of(3_000L, 3_500L, 4_500L),
                500L,
                f,
                9_000L,
                true,
                2,
                1,
                0,
                4);
    }

    // ------------------------------------------------------------------ AC-3: mark unsold -> make available -> edit

    @Test
    @Tag("AC-3")
    @Tag("BR-3")
    void unsoldPlayerCannotBeEditedUntilMadeAvailableThenEditedBasePriceSetsOpeningPrice() {
        LiveFixture f = standardLiveFixture();

        // Mark all 7 players UNSOLD so making only P available guarantees the next put-up picks P
        long p = -1L;
        for (int i = 0; i < 7; i++) {
            p = putUpAndMarkUnsold(f);
        }

        Map<String, Object> unsoldP = getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$");
        assertThat(unsoldP.get("status")).isEqualTo("UNSOLD");
        long v = ((Number) unsoldP.get("version")).longValue();

        // Editing UNSOLD player -> 409 PLAYER_LOCKED with playerStatus = "UNSOLD"
        Map<String, Object> editAttempt = editPlayerBody(
                validPlayerWithoutPhone(
                        (String) unsoldP.get("firstName"),
                        (String) unsoldP.get("lastName"),
                        (String) unsoldP.get("role"),
                        2_000L),
                v);
        Response blockedEdit = putPlayer(f.token(), f.id(), p, editAttempt);
        assertProblem(blockedEdit, 409, "PLAYER_LOCKED");
        assertThat((String) blockedEdit.path("playerStatus")).isEqualTo("UNSOLD");

        // Photo upload and delete are also blocked while UNSOLD
        Response blockedPhoto = putPhoto(f.token(), f.id(), p, validSmallJpeg(), "p.jpg", "image/jpeg");
        assertProblem(blockedPhoto, 409, "PLAYER_LOCKED");
        assertThat((String) blockedPhoto.path("playerStatus")).isEqualTo("UNSOLD");
        Response blockedDelete = deletePlayer(f.token(), f.id(), p);
        assertProblem(blockedDelete, 409, "PLAYER_LOCKED");
        assertThat((String) blockedDelete.path("playerStatus")).isEqualTo("UNSOLD");

        // Player unchanged
        assertThat((Map<String, Object>) getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$"))
                .isEqualTo(unsoldP);

        // Make P available -> 200 (version v + 1, basePrice still null)
        makeAvailable(f.token(), f.id(), p)
                .then()
                .statusCode(200)
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo((int) (v + 1)))
                .body("basePrice", equalTo(null));

        // Now edit P's basePrice to 2,000 -> 200 (version v + 2)
        Map<String, Object> validEdit = editPlayerBody(
                validPlayerWithoutPhone(
                        (String) unsoldP.get("firstName"),
                        (String) unsoldP.get("lastName"),
                        (String) unsoldP.get("role"),
                        2_000L),
                v + 1);
        putPlayer(f.token(), f.id(), p, validEdit)
                .then()
                .statusCode(200)
                .body("basePrice", equalTo(2_000))
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo((int) (v + 2)));

        // Put up -> deterministically picks P with openingPrice = 2,000
        Response putUpRes = putUp(f.token(), f.id());
        putUpRes.then().statusCode(201);
        Map<String, Object> openState = stateMap(putUpRes);
        assertThat(lotPlayerIdOf(openState)).isEqualTo(p);
        assertThat(((Number) lotOf(openState).get("openingPrice")).longValue()).isEqualTo(2_000L);
        assertThat(((Number) lotPlayerOf(openState).get("basePrice")).longValue()).isEqualTo(2_000L);
        assertOpenLotBeforeBids(
                openState,
                2_000L,
                List.of(2_000L, 2_500L, 3_500L),
                500L,
                f,
                13_000L,
                true,
                0,
                1,
                0,
                6);
    }

    // ------------------------------------------------------------------ AC-4: not unsold (AVAILABLE, IN_BIDDING, SOLD)

    @Test
    @Tag("AC-4")
    @Tag("BR-2")
    void availableInBiddingAndSoldPlayersReturn409PlayerNotUnsoldAndStayUnchanged() {
        LiveFixture f = standardLiveFixture();

        // 1. Sell one player -> SOLD
        Map<String, Object> firstOpen = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long soldId = lotPlayerIdOf(firstOpen);
        bid(f.owner(0).accessToken(), f.id(), lotIdOf(firstOpen), 0L, 1_000L).then().statusCode(200);
        sold(f.token(), f.id(), lotIdOf(firstOpen), 1L).then().statusCode(200);

        // 2. Put up a second player -> IN_BIDDING (leave lot open)
        Map<String, Object> secondOpen = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long inBiddingId = lotPlayerIdOf(secondOpen);

        // 3. Pick one remaining AVAILABLE player
        long availableId = f.playerIds().stream()
                .filter(id -> id != soldId && id != inBiddingId)
                .findFirst()
                .orElseThrow();

        Map<String, Object> soldBefore =
                getPlayer(f.token(), f.id(), soldId).then().statusCode(200).extract().path("$");
        Map<String, Object> inBiddingBefore =
                getPlayer(f.token(), f.id(), inBiddingId).then().statusCode(200).extract().path("$");
        Map<String, Object> availBefore =
                getPlayer(f.token(), f.id(), availableId).then().statusCode(200).extract().path("$");
        Map<String, Object> stateBefore =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());

        assertProblem(makeAvailable(f.token(), f.id(), availableId), 409, "PLAYER_NOT_UNSOLD");
        assertProblem(makeAvailable(f.token(), f.id(), inBiddingId), 409, "PLAYER_NOT_UNSOLD");
        assertProblem(makeAvailable(f.token(), f.id(), soldId), 409, "PLAYER_NOT_UNSOLD");

        // All three players and live state are completely untouched
        assertThat((Map<String, Object>) getPlayer(f.token(), f.id(), availableId).then().statusCode(200).extract().path("$"))
                .isEqualTo(availBefore);
        assertThat((Map<String, Object>) getPlayer(f.token(), f.id(), inBiddingId).then().statusCode(200).extract().path("$"))
                .isEqualTo(inBiddingBefore);
        assertThat((Map<String, Object>) getPlayer(f.token(), f.id(), soldId).then().statusCode(200).extract().path("$"))
                .isEqualTo(soldBefore);
        assertThat(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()))
                .isEqualTo(stateBefore);
    }

    // ------------------------------------------------------------------ AC-5: DRAFT & COMPLETED states

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void draftAndCompletedAuctionsReturn409AuctionNotLiveEvenWhenPlayersAreUnsold() {
        // 1. DRAFT auction -> 409 AUCTION_NOT_LIVE (NOT PLAYER_NOT_UNSOLD)
        LiveFixture draft = standardDraftFixture();
        long draftPlayerId = draft.player(0);
        Map<String, Object> draftBefore =
                getPlayer(draft.token(), draft.id(), draftPlayerId).then().statusCode(200).extract().path("$");

        assertProblem(makeAvailable(draft.token(), draft.id(), draftPlayerId), 409, "AUCTION_NOT_LIVE");
        assertThat((Map<String, Object>)
                        getPlayer(draft.token(), draft.id(), draftPlayerId).then().statusCode(200).extract().path("$"))
                .isEqualTo(draftBefore);

        // 2. COMPLETED auction with: (a) live-marked UNSOLD player, (b) SOLD player, (c) completion-marked UNSOLD players
        LiveFixture f = standardLiveFixture();
        long liveUnsoldId = putUpAndMarkUnsold(f);

        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long soldId = lotPlayerIdOf(open);
        bid(f.owner(0).accessToken(), f.id(), lotIdOf(open), 0L, 1_000L).then().statusCode(200);
        sold(f.token(), f.id(), lotIdOf(open), 1L).then().statusCode(200);

        long autoUnsoldId = f.playerIds().stream()
                .filter(id -> id != liveUnsoldId && id != soldId)
                .findFirst()
                .orElseThrow();

        complete(f.token(), f.id()).then().statusCode(200);

        Map<String, Object> liveUnsoldBefore =
                getPlayer(f.token(), f.id(), liveUnsoldId).then().statusCode(200).extract().path("$");
        Map<String, Object> autoUnsoldBefore =
                getPlayer(f.token(), f.id(), autoUnsoldId).then().statusCode(200).extract().path("$");
        assertThat(liveUnsoldBefore.get("status")).isEqualTo("UNSOLD");
        assertThat(autoUnsoldBefore.get("status")).isEqualTo("UNSOLD");

        assertProblem(makeAvailable(f.token(), f.id(), liveUnsoldId), 409, "AUCTION_NOT_LIVE");
        assertProblem(makeAvailable(f.token(), f.id(), autoUnsoldId), 409, "AUCTION_NOT_LIVE");
        assertProblem(makeAvailable(f.token(), f.id(), soldId), 409, "AUCTION_NOT_LIVE");

        // All players and COMPLETED counts remain unchanged
        assertThat((Map<String, Object>)
                        getPlayer(f.token(), f.id(), liveUnsoldId).then().statusCode(200).extract().path("$"))
                .isEqualTo(liveUnsoldBefore);
        assertThat((Map<String, Object>)
                        getPlayer(f.token(), f.id(), autoUnsoldId).then().statusCode(200).extract().path("$"))
                .isEqualTo(autoUnsoldBefore);
        assertCounts(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                0,
                0,
                1,
                6);
    }

    // ------------------------------------------------------------------ AC-6 & BR-1 & BR-5: access, auth, 404, order

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void teamOwnersAndOtherAuctioneersReceive403NotAuctionOwnerAndLeavePlayerUnchanged() {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);
        Map<String, Object> before = getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$");

        TestUser o1 = f.owner(0);
        TestUser o2 = f.owner(1);
        TestUser b = registerUserAccount("Bala", "Murthy");

        for (TestUser caller : List.of(o1, o2, b)) {
            assertProblem(makeAvailable(caller.accessToken(), f.id(), p), 403, "NOT_AUCTION_OWNER");
        }

        assertThat((Map<String, Object>) getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("$"))
                .isEqualTo(before);
        assertCounts(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                6,
                0,
                0,
                1);
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    @Tag("BR-5")
    void missingMalformedAndForgedTokensReturn401UnauthenticatedBeforeAnyOtherCheck() throws Exception {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);
        String wrongKey = wrongKeyToken(f.token());
        String wrongIss = wrongIssuerToken(f.token());
        String altered = alteredPayloadToken(f.token());

        for (String auctionId : List.of(f.id(), unknownAuctionId())) {
            for (Object playerId : List.of(p, "abc")) {
                String path = makeAvailablePath(auctionId, playerId);

                assertProblem(given().post(path), 401, "UNAUTHENTICATED");
                for (String badAuth : List.of("Bearer abc.def.ghi", "Bearer ", "Basic YTpi")) {
                    assertProblem(given().header("Authorization", badAuth).post(path), 401, "UNAUTHENTICATED");
                }
                for (String badJwt : List.of(wrongKey, wrongIss, altered)) {
                    assertProblem(makeAvailable(badJwt, auctionId, playerId), 401, "UNAUTHENTICATED");
                }
            }
        }

        // Player remains UNSOLD
        getPlayer(f.token(), f.id(), p).then().statusCode(200).body("status", equalTo("UNSOLD"));
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void unknownMalformedAndDeletedAuctionIdsReturn404AuctionNotFound() {
        LiveFixture draft = standardDraftFixture();
        String deletedId = draft.id();
        deleteAuction(draft.token(), deletedId).then().statusCode(204);

        String twelve = unknownAuctionId();
        for (String badAuctionId : List.of(twelve, twelve.substring(0, 11), twelve + "x", "1", "0", "-1", deletedId)) {
            assertProblem(makeAvailable(draft.token(), badAuctionId, 1L), 404, "AUCTION_NOT_FOUND");
            assertProblem(makeAvailable(draft.token(), badAuctionId, "abc"), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void unknownMalformedNonPositiveAndForeignAuctionPlayerIdsReturn404PlayerNotFound() {
        LiveFixture liveA = standardLiveFixture();
        // Same owner A's separate DRAFT auction (allowed alongside A's LIVE auction)
        LiveFixture draftSameOwner = standardDraftFixture(liveA.a());
        long sameOwnerOtherAuctionPlayer = draftSameOwner.player(0);

        // Different owner B's LIVE auction with an UNSOLD player
        LiveFixture liveB = standardLiveFixture();
        long otherOwnerUnsoldPlayer = putUpAndMarkUnsold(liveB);

        List<Object> badPlayerIds = List.of(
                99_999L,
                999_999_999L,
                0,
                -1,
                -999,
                "abc",
                "1.5",
                "99999999999999999999999",
                sameOwnerOtherAuctionPlayer,
                otherOwnerUnsoldPlayer);

        for (Object badId : badPlayerIds) {
            assertProblem(makeAvailable(liveA.token(), liveA.id(), badId), 404, "PLAYER_NOT_FOUND");
        }

        // Neither foreign player was altered
        getPlayer(liveA.token(), draftSameOwner.id(), sameOwnerOtherAuctionPlayer)
                .then()
                .statusCode(200)
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo(0));
        getPlayer(liveB.token(), liveB.id(), otherOwnerUnsoldPlayer)
                .then()
                .statusCode(200)
                .body("status", equalTo("UNSOLD"));
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-5")
    void checkOrderStrictlyFollowsBr5Precedence() {
        LiveFixture draft = standardDraftFixture();
        LiveFixture completed = standardCompletedFixture();
        LiveFixture live = standardLiveFixture();
        TestUser b = registerUserAccount("Bala", "Verma");

        // 1. 401 before 404 AUCTION_NOT_FOUND
        assertProblem(given().post(makeAvailablePath(unknownAuctionId(), "abc")), 401, "UNAUTHENTICATED");

        // 2. 404 AUCTION_NOT_FOUND before 403 NOT_AUCTION_OWNER
        assertProblem(makeAvailable(b.accessToken(), unknownAuctionId(), "abc"), 404, "AUCTION_NOT_FOUND");

        // 3. 403 NOT_AUCTION_OWNER before 409 AUCTION_NOT_LIVE (DRAFT & COMPLETED) and before 404 PLAYER_NOT_FOUND
        for (TestUser nonOwner : List.of(draft.owner(0), b)) {
            assertProblem(makeAvailable(nonOwner.accessToken(), draft.id(), "abc"), 403, "NOT_AUCTION_OWNER");
            assertProblem(makeAvailable(nonOwner.accessToken(), draft.id(), 99_999L), 403, "NOT_AUCTION_OWNER");
        }
        for (TestUser nonOwner : List.of(completed.owner(0), b)) {
            assertProblem(makeAvailable(nonOwner.accessToken(), completed.id(), "abc"), 403, "NOT_AUCTION_OWNER");
            assertProblem(makeAvailable(nonOwner.accessToken(), completed.id(), 99_999L), 403, "NOT_AUCTION_OWNER");
        }
        for (TestUser nonOwner : List.of(live.owner(0), b)) {
            assertProblem(makeAvailable(nonOwner.accessToken(), live.id(), "abc"), 403, "NOT_AUCTION_OWNER");
            assertProblem(makeAvailable(nonOwner.accessToken(), live.id(), 99_999L), 403, "NOT_AUCTION_OWNER");
        }

        // 4. 409 AUCTION_NOT_LIVE before 404 PLAYER_NOT_FOUND (invalid/unknown playerId on DRAFT & COMPLETED!)
        for (Object invalidPlayerId : List.of(99_999L, 0, -1, "abc")) {
            assertProblem(makeAvailable(draft.token(), draft.id(), invalidPlayerId), 409, "AUCTION_NOT_LIVE");
            assertProblem(makeAvailable(completed.token(), completed.id(), invalidPlayerId), 409, "AUCTION_NOT_LIVE");
        }

        // 5. 404 PLAYER_NOT_FOUND before 409 PLAYER_NOT_UNSOLD
        assertProblem(makeAvailable(live.token(), live.id(), 99_999L), 404, "PLAYER_NOT_FOUND");
        assertProblem(makeAvailable(live.token(), live.id(), "abc"), 404, "PLAYER_NOT_FOUND");

        // 6. 409 PLAYER_NOT_UNSOLD for existing non-UNSOLD player in LIVE auction
        assertProblem(makeAvailable(live.token(), live.id(), live.player(0)), 409, "PLAYER_NOT_UNSOLD");
    }

    // ------------------------------------------------------------------ AC-7: twice (sequential + concurrent)

    @Test
    @Tag("AC-7")
    @Tag("BR-2")
    void callingMakeAvailableTwiceReturns200Then409PlayerNotUnsold() {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);

        long versionBefore = ((Number) getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("version"))
                .longValue();

        // First call -> 200
        makeAvailable(f.token(), f.id(), p)
                .then()
                .statusCode(200)
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo((int) (versionBefore + 1)));

        // Second call -> 409 PLAYER_NOT_UNSOLD
        assertProblem(makeAvailable(f.token(), f.id(), p), 409, "PLAYER_NOT_UNSOLD");

        // Player remains AVAILABLE with version incremented only once
        getPlayer(f.token(), f.id(), p)
                .then()
                .statusCode(200)
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo((int) (versionBefore + 1)));
        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                7,
                0,
                0,
                0);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-2")
    @Tag("EDGE")
    void concurrentMakeAvailableCallsReturnExactlyOne200AndOne409PlayerNotUnsold() throws Exception {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);

        long versionBefore = ((Number) getPlayer(f.token(), f.id(), p).then().statusCode(200).extract().path("version"))
                .longValue();
        long seqBefore = seqOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()));

        List<Response> responses = together(
                () -> makeAvailable(f.token(), f.id(), p),
                () -> makeAvailable(f.token(), f.id(), p));

        List<Integer> statuses = responses.stream().map(Response::statusCode).sorted().toList();
        assertThat(statuses).containsExactly(200, 409);

        Response winner = responses.stream().filter(r -> r.statusCode() == 200).findFirst().orElseThrow();
        Response loser = responses.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow();

        winner.then()
                .body("id", equalTo((int) p))
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo((int) (versionBefore + 1)));
        assertProblem(loser, 409, "PLAYER_NOT_UNSOLD");

        // Final persisted state reflects exactly one transition and one seq increment
        getPlayer(f.token(), f.id(), p)
                .then()
                .statusCode(200)
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo((int) (versionBefore + 1)));
        Map<String, Object> liveAfter =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertNoOpenLotState(liveAfter, "LIVE", f, 7, 0, 0, 0);
        assertThat(seqOf(liveAfter)).isEqualTo(seqBefore + 1);
    }

    // ------------------------------------------------------------------ AC-8: SSE player-available live event

    @Test
    @Tag("AC-8")
    @Tag("BR-3")
    void makeAvailableEmitsPlayerAvailableSseEventWithNextSeqPlayerIdAndUpdatedCounts() throws Exception {
        LiveFixture f = standardLiveFixture();
        LiveFixture other = standardLiveFixture();

        try (SseConnection anonStream = openStream(port, f.id());
                SseConnection ownerStream = openStream(port, f.id(), f.owner(0).accessToken());
                SseConnection otherStream = openStream(port, other.id())) {
            assertStreamOpened(anonStream);
            assertStreamOpened(ownerStream);
            assertStreamOpened(otherStream);

            long seq0 = seqOf(assertSnapshotEvent(anonStream.nextEvent(), "LIVE"));
            assertSnapshotEvent(ownerStream.nextEvent(), "LIVE");
            assertSnapshotEvent(otherStream.nextEvent(), "LIVE");

            // 1. Put up -> lot-opened (seq0 + 1)
            Map<String, Object> opened = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(opened);
            long p = lotPlayerIdOf(opened);
            assertLotOpenedEvent(anonStream.nextEvent(), seq0 + 1);
            assertLotOpenedEvent(ownerStream.nextEvent(), seq0 + 1);

            // 2. Mark unsold -> unsold (seq0 + 2)
            unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
            assertUnsoldEvent(anonStream.nextEvent(), seq0 + 2, p, 6, 0, 0, 1);
            assertUnsoldEvent(ownerStream.nextEvent(), seq0 + 2, p, 6, 0, 0, 1);

            // 3. Make P available -> player-available (seq0 + 3)
            makeAvailable(f.token(), f.id(), p).then().statusCode(200);

            SseEvent anonEv = anonStream.nextEvent();
            SseEvent ownerEv = ownerStream.nextEvent();

            assertNoFullPhonesInRaw(anonEv.data(), f);
            Map<String, Object> anonData = anonEv.json();
            long seq = assertEventNameAndSeq(anonEv, "player-available", anonData);
            assertThat(seq).isEqualTo(seq0 + 3);
            assertThat(((Number) anonData.get("playerId")).longValue()).isEqualTo(p);
            assertCounts(anonData, 7, 0, 0, 0);

            // Concurrent authenticated stream receives the exact same event and seq
            assertThat(ownerEv.event()).isEqualTo("player-available");
            assertThat(ownerEv.id()).isEqualTo(anonEv.id());
            assertThat(ownerEv.json()).isEqualTo(anonData);

            // Other auction's stream receives no leaked event
            otherStream.assertNoEventFor(Duration.ofMillis(300));

            // Rejected make-available calls must NOT emit any SSE event
            assertProblem(makeAvailable(f.token(), f.id(), p), 409, "PLAYER_NOT_UNSOLD");
            assertProblem(makeAvailable(f.owner(0).accessToken(), f.id(), p), 403, "NOT_AUCTION_OWNER");
            assertProblem(makeAvailable(f.token(), f.id(), 99_999L), 404, "PLAYER_NOT_FOUND");
            anonStream.assertNoEventFor(Duration.ofMillis(300));

            // A late-joining stream after make-available gets a snapshot at seq0 + 3 matching GET /live/state
            Map<String, Object> httpState =
                    stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
            try (SseConnection lateStream = openStream(port, f.id())) {
                assertStreamOpened(lateStream);
                Map<String, Object> lateSnap = assertSnapshotEvent(lateStream.nextEvent(), "LIVE");
                assertThat(seqOf(lateSnap)).isEqualTo(seq0 + 3);
                assertCounts(lateSnap, 7, 0, 0, 0);
                assertThat(lateSnap).isEqualTo(httpState);
            }

            // Next lot-opened continues consecutive seq numbering at seq0 + 4
            putUp(f.token(), f.id()).then().statusCode(201);
            assertLotOpenedEvent(anonStream.nextEvent(), seq0 + 4);
            assertLotOpenedEvent(ownerStream.nextEvent(), seq0 + 4);
        }
    }
}
