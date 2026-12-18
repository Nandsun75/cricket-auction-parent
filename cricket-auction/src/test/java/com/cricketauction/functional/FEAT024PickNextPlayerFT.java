package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_BUDGET;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MAX_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoFullPhones;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.assertOpenLotBeforeBids;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotAuctionBody;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotsPath;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardCompletedFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.LiveStreamTestHelper.assertLotOpenedEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertNoFullPhonesInRaw;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.assertUnsoldEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.playerPath;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-024 (Auctioneer picks the next player to put up) black-box functional tests covering AC-1..AC-6 and
 * BR-1..BR-5: {@code POST /api/v1/auctions/{id}/lots} with an optional {@code {"playerId": ...}} body. A chosen
 * AVAILABLE player is put up; no body / no playerId keeps the random pick; SOLD, UNSOLD and IN_BIDDING players are
 * rejected with 409 PLAYER_NOT_AVAILABLE; a player outside the auction is 404 PLAYER_NOT_FOUND; an open lot is
 * 409 LOT_ALREADY_OPEN; the existing owner/state checks stay; concurrent picks open exactly one lot; viewers get
 * the same {@code lot-opened} event for chosen and random picks.
 *
 * <p>Standard fixture (FEAT-007): budget 15,000, min bid 1,000, increment 500, min 3 / max 4 players per team,
 * 2 accepted teams, 7 players without base price, so an open lot before bids has opening price 1,000, bid options
 * [1000, 1500, 2500], raise 500 and max bid 13,000.
 */
@Tag("FEAT-024")
class FEAT024PickNextPlayerFT extends FunctionalTestBase {

    private static final List<Long> STD_OPTIONS = List.of(1_000L, 1_500L, 2_500L);

    // ------------------------------------------------------------------ HTTP helpers

    /** POST .../lots with JSON body {"playerId": playerId}. */
    static Response putUpChosen(String token, String auctionId, Object playerId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playerId", playerId);
        return authed(token).contentType(ContentType.JSON).body(body).post(lotsPath(auctionId));
    }

    static Response makeAvailable(String token, String auctionId, long playerId) {
        return authed(token).post(playerPath(auctionId, playerId) + "/make-available");
    }

    static String playerStatus(LiveFixture f, long playerId) {
        return getPlayer(f.token(), f.id(), playerId).then().statusCode(200).extract().path("status");
    }

    static long playerVersion(LiveFixture f, long playerId) {
        return ((Number) getPlayer(f.token(), f.id(), playerId).then().statusCode(200).extract().path("version"))
                .longValue();
    }

    static Map<String, Object> liveState(LiveFixture f) {
        return stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
    }

    static Map<String, Object> created(Response response) {
        assertThat(response.statusCode()).as("status of %s", response.asString()).isEqualTo(201);
        return stateMap(response);
    }

    /** Chooses {@code playerId}, then marks that lot UNSOLD. */
    static void chooseAndMarkUnsold(LiveFixture f, long playerId) {
        Map<String, Object> s = created(putUpChosen(f.token(), f.id(), playerId));
        assertThat(lotPlayerIdOf(s)).isEqualTo(playerId);
        unsold(f.token(), f.id(), lotIdOf(s), 0L).then().statusCode(200);
    }

    /** Chooses {@code playerId} and sells it to team 0 at the min bid. */
    static void chooseAndSell(LiveFixture f, long playerId) {
        Map<String, Object> s = created(putUpChosen(f.token(), f.id(), playerId));
        assertThat(lotPlayerIdOf(s)).isEqualTo(playerId);
        bid(f.owner(0).accessToken(), f.id(), lotIdOf(s), 0L, 1_000L).then().statusCode(200);
        sold(f.token(), f.id(), lotIdOf(s), 1L).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-1: chosen AVAILABLE player is put up

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("BR-5")
    void chosenAvailablePlayerIsPutUpAndBecomesInBidding() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(4);
        long seqBefore = seqOf(liveState(f));

        Response res = putUpChosen(f.token(), f.id(), p);
        Map<String, Object> state = created(res);

        // Same live-state shape as a random pick (BR-5), with the chosen player in the lot.
        assertOpenLotBeforeBids(state, 1_000L, STD_OPTIONS, 500L, f, 13_000L, true, 6, 1, 0, 0);
        assertThat(lotPlayerIdOf(state)).isEqualTo(p);
        assertThat(seqOf(state)).isGreaterThan(seqBefore);
        assertNoFullPhones(res, f);

        assertThat(playerStatus(f, p)).isEqualTo("IN_BIDDING");
        Map<String, Object> after = liveState(f);
        assertThat(lotIdOf(after)).isEqualTo(lotIdOf(state));
        assertThat(lotPlayerIdOf(after)).isEqualTo(p);
        for (long other : f.playerIds()) {
            if (other != p) {
                assertThat(playerStatus(f, other)).isEqualTo("AVAILABLE");
            }
        }
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void successiveChosenPicksFollowTheAuctioneersOrder() {
        LiveFixture f = standardLiveFixture();
        List<Long> order = List.of(f.player(6), f.player(2), f.player(5), f.player(0));
        int done = 0;
        for (long p : order) {
            Map<String, Object> s = created(putUpChosen(f.token(), f.id(), p));
            assertThat(lotPlayerIdOf(s)).isEqualTo(p);
            assertCounts(s, 7 - done - 1, 1, 0, done);
            unsold(f.token(), f.id(), lotIdOf(s), 0L).then().statusCode(200);
            done++;
        }
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void playerMadeAvailableAgainCanBeChosen() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(3);
        chooseAndMarkUnsold(f, p);
        makeAvailable(f.token(), f.id(), p).then().statusCode(200);
        assertThat(playerStatus(f, p)).isEqualTo("AVAILABLE");

        Map<String, Object> s = created(putUpChosen(f.token(), f.id(), p));
        assertThat(lotPlayerIdOf(s)).isEqualTo(p);
        assertCounts(s, 6, 1, 0, 0);
        assertThat(playerStatus(f, p)).isEqualTo("IN_BIDDING");
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void playerAddedWhileLiveCanBeChosen() {
        LiveFixture f = standardLiveFixture();
        long added = createPlayerId(
                f.token(), f.id(), validPlayerWithoutPhone("Late" + letters(4), "Entry", "BOWLER", null));

        Map<String, Object> s = created(putUpChosen(f.token(), f.id(), added));
        assertThat(lotPlayerIdOf(s)).isEqualTo(added);
        assertCounts(s, 7, 1, 0, 0);
        assertThat(playerStatus(f, added)).isEqualTo("IN_BIDDING");
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void unknownExtraFieldsAreIgnoredAndChosenPlayerStillUsed() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(5);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playerId", p);
        body.put("openingPrice", 999_999L);
        body.put("extra", "ignored");

        Map<String, Object> s = created(
                authed(f.token()).contentType(ContentType.JSON).body(body).post(lotsPath(f.id())));
        assertOpenLotBeforeBids(s, 1_000L, STD_OPTIONS, 500L, f, 13_000L, true, 6, 1, 0, 0);
        assertThat(lotPlayerIdOf(s)).isEqualTo(p);
    }

    // ------------------------------------------------------------------ AC-2: random stays the default

    @Test
    @Tag("AC-2")
    @Tag("BR-1")
    void noBodyPutsUpARandomAvailablePlayer() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> s = created(putUp(f.token(), f.id()));
        assertOpenLotBeforeBids(s, 1_000L, STD_OPTIONS, 500L, f, 13_000L, true, 6, 1, 0, 0);
        assertThat(playerStatus(f, lotPlayerIdOf(s))).isEqualTo("IN_BIDDING");
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-1")
    void emptyJsonObjectWithoutPlayerIdPutsUpARandomPlayer() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> s = created(
                authed(f.token()).contentType(ContentType.JSON).body("{}").post(lotsPath(f.id())));
        assertOpenLotBeforeBids(s, 1_000L, STD_OPTIONS, 500L, f, 13_000L, true, 6, 1, 0, 0);
        assertThat(playerStatus(f, lotPlayerIdOf(s))).isEqualTo("IN_BIDDING");
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-1")
    @Tag("EDGE")
    void emptyBodyWithJsonContentTypePutsUpARandomPlayer() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> s = created(
                authed(f.token()).contentType(ContentType.JSON).body("").post(lotsPath(f.id())));
        assertOpenLotBeforeBids(s, 1_000L, STD_OPTIONS, 500L, f, 13_000L, true, 6, 1, 0, 0);
    }

    @Test
    @Tag("AC-2")
    @Tag("AC-3")
    @Tag("BR-1")
    @Tag("BR-2")
    void randomPickOnlyTakesAvailablePlayersAndNoPlayerAvailableIsForRandomPickOnly() {
        LiveFixture f = standardLiveFixture();
        long soldId = f.player(0);
        long unsoldId = f.player(1);
        chooseAndSell(f, soldId);
        chooseAndMarkUnsold(f, unsoldId);

        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            Map<String, Object> s = created(putUp(f.token(), f.id()));
            long picked = lotPlayerIdOf(s);
            assertThat(picked).isNotIn(soldId, unsoldId);
            assertThat(seen.add(picked)).as("random pick repeated player %s", picked).isTrue();
            unsold(f.token(), f.id(), lotIdOf(s), 0L).then().statusCode(200);
        }

        // No AVAILABLE player left: random pick -> NO_PLAYER_AVAILABLE; chosen pick -> PLAYER_NOT_AVAILABLE.
        assertConflictWithState(putUp(f.token(), f.id()), "NO_PLAYER_AVAILABLE");
        Map<String, Object> st = assertConflictWithState(putUpChosen(f.token(), f.id(), unsoldId), "PLAYER_NOT_AVAILABLE");
        assertThat(st.get("lot")).isNull();
        assertCounts(st, 0, 0, 1, 6);
        assertConflictWithState(putUpChosen(f.token(), f.id(), soldId), "PLAYER_NOT_AVAILABLE");
    }

    // ------------------------------------------------------------------ AC-3: SOLD / UNSOLD / IN_BIDDING rejected

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void soldPlayerCannotBeChosen() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(2);
        chooseAndSell(f, p);
        long seqBefore = seqOf(liveState(f));
        long versionBefore = playerVersion(f, p);

        Response res = putUpChosen(f.token(), f.id(), p);
        Map<String, Object> st = assertConflictWithState(res, "PLAYER_NOT_AVAILABLE");
        assertThat(st.get("lot")).isNull();
        assertCounts(st, 6, 0, 1, 0);
        assertNoFullPhones(res, f);

        assertThat(playerStatus(f, p)).isEqualTo("SOLD");
        assertThat(playerVersion(f, p)).isEqualTo(versionBefore);
        Map<String, Object> after = liveState(f);
        assertThat(after.get("lot")).isNull();
        assertThat(seqOf(after)).isEqualTo(seqBefore);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void unsoldPlayerCannotBeChosen() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(6);
        chooseAndMarkUnsold(f, p);
        long seqBefore = seqOf(liveState(f));
        long versionBefore = playerVersion(f, p);

        Map<String, Object> st = assertConflictWithState(putUpChosen(f.token(), f.id(), p), "PLAYER_NOT_AVAILABLE");
        assertNoOpenLotState(st, "LIVE", f, 6, 0, 0, 1);
        assertThat(seqOf(st)).isEqualTo(seqBefore);

        assertThat(playerStatus(f, p)).isEqualTo("UNSOLD");
        assertThat(playerVersion(f, p)).isEqualTo(versionBefore);
        assertThat(liveState(f).get("lot")).isNull();
    }

    /**
     * The chosen player is IN_BIDDING in the lot that is open. AC-3 names PLAYER_NOT_AVAILABLE, AC-5 names
     * LOT_ALREADY_OPEN for any open lot; which code wins is pending with the BA, so either 409 is accepted here,
     * and the test pins down that nothing changes.
     */
    @Test
    @Tag("AC-3")
    @Tag("AC-5")
    @Tag("BR-2")
    void inBiddingPlayerCannotBeChosenAgain() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(1);
        Map<String, Object> open = created(putUpChosen(f.token(), f.id(), p));
        long seqBefore = seqOf(liveState(f));

        Response res = putUpChosen(f.token(), f.id(), p);
        assertThat(res.statusCode()).as("status of %s", res.asString()).isEqualTo(409);
        String code = res.path("errorCode");
        assertThat(code).isIn("PLAYER_NOT_AVAILABLE", "LOT_ALREADY_OPEN");
        Map<String, Object> st = assertConflictWithState(res, code);
        assertThat(lotIdOf(st)).isEqualTo(lotIdOf(open));
        assertThat(((Number) lotOf(st).get("version")).longValue()).isEqualTo(0L);
        assertCounts(st, 6, 1, 0, 0);

        Map<String, Object> after = liveState(f);
        assertThat(lotIdOf(after)).isEqualTo(lotIdOf(open));
        assertThat(seqOf(after)).isEqualTo(seqBefore);
        assertThat(playerStatus(f, p)).isEqualTo("IN_BIDDING");
    }

    // ------------------------------------------------------------------ AC-4: player not in this auction

    @Test
    @Tag("AC-4")
    void playerOfAnotherAuctioneersAuctionIsNotFound() {
        LiveFixture f = standardLiveFixture();
        LiveFixture other = standardLiveFixture();
        long foreign = other.player(0);
        long seqBefore = seqOf(liveState(f));

        assertProblem(putUpChosen(f.token(), f.id(), foreign), 404, "PLAYER_NOT_FOUND");

        Map<String, Object> after = liveState(f);
        assertNoOpenLotState(after, "LIVE", f, 7, 0, 0, 0);
        assertThat(seqOf(after)).isEqualTo(seqBefore);
        assertThat(playerStatus(other, foreign)).isEqualTo("AVAILABLE");
        assertThat(liveState(other).get("lot")).isNull();
    }

    @Test
    @Tag("AC-4")
    void playerOfMyOwnOtherAuctionIsNotFound() {
        LiveFixture f = standardLiveFixture();
        String draftId = createAuctionId(
                f.token(),
                lotAuctionBody(
                        STANDARD_BUDGET, STANDARD_MIN_BID, STANDARD_INCREMENT, null, STANDARD_MIN_PLAYERS,
                        STANDARD_MAX_PLAYERS));
        long mine = createPlayerId(
                f.token(), draftId, validPlayerWithoutPhone("Other" + letters(4), "Squad", "BATSMAN", null));

        assertProblem(putUpChosen(f.token(), f.id(), mine), 404, "PLAYER_NOT_FOUND");
        assertNoOpenLotState(liveState(f), "LIVE", f, 7, 0, 0, 0);
        assertThat(getPlayer(f.token(), draftId, mine).then().statusCode(200).extract().<String>path("status"))
                .isEqualTo("AVAILABLE");
    }

    @Test
    @Tag("AC-4")
    void unknownPlayerIdIsNotFound() {
        LiveFixture f = standardLiveFixture();
        long seqBefore = seqOf(liveState(f));

        assertProblem(putUpChosen(f.token(), f.id(), 99_999_999L), 404, "PLAYER_NOT_FOUND");

        Map<String, Object> after = liveState(f);
        assertNoOpenLotState(after, "LIVE", f, 7, 0, 0, 0);
        assertThat(seqOf(after)).isEqualTo(seqBefore);
    }

    @Test
    @Tag("AC-4")
    void playerDeletedBeforeTheStartIsNotFound() {
        LiveFixture f = standardDraftFixture();
        // An extra player keeps the start readiness of the standard fixture once one player is deleted.
        long deleted = createPlayerId(
                f.token(), f.id(), validPlayerWithoutPhone("Gone" + letters(4), "Soon", "BATSMAN", null));
        deletePlayer(f.token(), f.id(), deleted).then().statusCode(204);
        start(f.token(), f.id()).then().statusCode(200);

        assertProblem(putUpChosen(f.token(), f.id(), deleted), 404, "PLAYER_NOT_FOUND");
        assertThat(liveState(f).get("lot")).isNull();
    }

    // ------------------------------------------------------------------ AC-5: a lot is already open

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void choosingWhileALotIsOpenIsRejectedAndThePlayerStaysAvailable() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> open = created(putUp(f.token(), f.id()));
        long openPlayer = lotPlayerIdOf(open);
        long q = f.playerIds().stream().filter(id -> id != openPlayer).findFirst().orElseThrow();
        long qVersion = playerVersion(f, q);
        long seqBefore = seqOf(liveState(f));

        Map<String, Object> st = assertConflictWithState(putUpChosen(f.token(), f.id(), q), "LOT_ALREADY_OPEN");
        assertThat(lotIdOf(st)).isEqualTo(lotIdOf(open));
        assertThat(lotPlayerIdOf(st)).isEqualTo(openPlayer);
        assertCounts(st, 6, 1, 0, 0);

        assertThat(playerStatus(f, q)).isEqualTo("AVAILABLE");
        assertThat(playerVersion(f, q)).isEqualTo(qVersion);
        Map<String, Object> after = liveState(f);
        assertThat(lotIdOf(after)).isEqualTo(lotIdOf(open));
        assertThat(seqOf(after)).isEqualTo(seqBefore);

        // Once the open lot is closed, the same player can be chosen.
        unsold(f.token(), f.id(), lotIdOf(open), 0L).then().statusCode(200);
        Map<String, Object> next = created(putUpChosen(f.token(), f.id(), q));
        assertThat(lotPlayerIdOf(next)).isEqualTo(q);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void choosingWhileAChosenLotIsOpenIsRejected() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> open = created(putUpChosen(f.token(), f.id(), f.player(0)));

        Map<String, Object> st =
                assertConflictWithState(putUpChosen(f.token(), f.id(), f.player(1)), "LOT_ALREADY_OPEN");
        assertThat(lotIdOf(st)).isEqualTo(lotIdOf(open));
        assertThat(playerStatus(f, f.player(1))).isEqualTo("AVAILABLE");

        // A random request while that lot is open is rejected the same way.
        assertConflictWithState(putUp(f.token(), f.id()), "LOT_ALREADY_OPEN");
    }

    // ------------------------------------------------------------------ AC-6: viewers receive lot-opened

    @Test
    @Tag("AC-6")
    @Tag("BR-5")
    @SuppressWarnings("unchecked")
    void viewersReceiveLotOpenedForTheChosenPlayer() throws Exception {
        LiveFixture f = standardLiveFixture();
        LiveFixture other = standardLiveFixture();

        try (SseConnection anon = openStream(port, f.id());
                SseConnection owner = openStream(port, f.id(), f.owner(0).accessToken());
                SseConnection otherStream = openStream(port, other.id())) {
            assertStreamOpened(anon);
            assertStreamOpened(owner);
            assertStreamOpened(otherStream);
            long seq0 = seqOf(assertSnapshotEvent(anon.nextEvent(), "LIVE"));
            assertSnapshotEvent(owner.nextEvent(), "LIVE");
            assertSnapshotEvent(otherStream.nextEvent(), "LIVE");

            long p = f.player(5);
            Map<String, Object> state = created(putUpChosen(f.token(), f.id(), p));

            var anonEv = anon.nextEvent();
            var ownerEv = owner.nextEvent();
            assertNoFullPhonesInRaw(anonEv.data(), f);
            Map<String, Object> data = assertLotOpenedEvent(anonEv, seq0 + 1);
            Map<String, Object> lot = (Map<String, Object>) data.get("lot");
            assertThat(((Number) ((Map<String, Object>) lot.get("player")).get("id")).longValue()).isEqualTo(p);
            assertThat(lot).isEqualTo(lotOf(state));
            assertThat(data.get("teams")).isEqualTo(state.get("teams"));
            assertThat(data.get("counts")).isEqualTo(state.get("counts"));
            assertThat(seqOf(data)).isEqualTo(seqOf(state));
            assertThat(ownerEv.event()).isEqualTo("lot-opened");
            assertThat(ownerEv.id()).isEqualTo(anonEv.id());
            assertThat(ownerEv.json()).isEqualTo(data);
            otherStream.assertNoEventFor(Duration.ofMillis(300));

            // Rejected chosen picks emit nothing.
            assertProblem(putUpChosen(f.token(), f.id(), f.player(0)), 409, "LOT_ALREADY_OPEN");
            anon.assertNoEventFor(Duration.ofMillis(300));

            unsold(f.token(), f.id(), lotIdOf(state), 0L).then().statusCode(200);
            assertUnsoldEvent(anon.nextEvent(), seq0 + 2, p, 6, 0, 0, 1);
            assertProblem(putUpChosen(f.token(), f.id(), p), 409, "PLAYER_NOT_AVAILABLE");
            assertProblem(putUpChosen(f.token(), f.id(), 99_999_999L), 404, "PLAYER_NOT_FOUND");
            anon.assertNoEventFor(Duration.ofMillis(300));

            // A random pick produces the same event shape with the next seq (BR-5).
            Map<String, Object> randomState = created(putUp(f.token(), f.id()));
            Map<String, Object> randomData = assertLotOpenedEvent(anon.nextEvent(), seq0 + 3);
            assertThat(randomData.keySet()).isEqualTo(data.keySet());
            assertThat(randomData.get("lot")).isEqualTo(lotOf(randomState));
        }
    }

    // ------------------------------------------------------------------ BR-3: existing checks stay

    @Test
    @Tag("BR-3")
    void missingMalformedOrForgedTokensAre401AndNothingIsPutUp() throws Exception {
        LiveFixture f = standardLiveFixture();
        long p = f.player(0);
        Map<String, Object> body = Map.of("playerId", p);

        assertProblem(
                given().contentType(ContentType.JSON).body(body).post(lotsPath(f.id())), 401, "UNAUTHENTICATED");
        assertProblem(
                given().header("Authorization", "Bearer ").contentType(ContentType.JSON).body(body)
                        .post(lotsPath(f.id())),
                401,
                "UNAUTHENTICATED");
        assertProblem(
                given().header("Authorization", "Basic abc").contentType(ContentType.JSON).body(body)
                        .post(lotsPath(f.id())),
                401,
                "UNAUTHENTICATED");
        for (String bad : List.of(wrongKeyToken(f.token()), wrongIssuerToken(f.token()), alteredPayloadToken(f.token()))) {
            assertProblem(putUpChosen(bad, f.id(), p), 401, "UNAUTHENTICATED");
        }
        assertThat(playerStatus(f, p)).isEqualTo("AVAILABLE");
        assertThat(liveState(f).get("lot")).isNull();
    }

    @Test
    @Tag("BR-3")
    void teamOwnersAndOtherUsersCannotChooseAPlayer() {
        LiveFixture f = standardLiveFixture();
        LiveFixture otherAuctioneers = standardLiveFixture();
        TestUser stranger = registerUserAccount("Bala", "Iyer");
        long p = f.player(3);

        List<String> callers = List.of(
                f.owner(0).accessToken(),
                f.owner(1).accessToken(),
                stranger.accessToken(),
                otherAuctioneers.token());
        for (String caller : callers) {
            assertProblem(putUpChosen(caller, f.id(), p), 403, "NOT_AUCTION_OWNER");
        }
        assertThat(playerStatus(f, p)).isEqualTo("AVAILABLE");
        assertNoOpenLotState(liveState(f), "LIVE", f, 7, 0, 0, 0);
    }

    @Test
    @Tag("BR-3")
    void draftAndCompletedAuctionsRejectAChosenPlayerWithAuctionNotLive() {
        LiveFixture draft = standardDraftFixture();
        assertProblem(putUpChosen(draft.token(), draft.id(), draft.player(0)), 409, "AUCTION_NOT_LIVE");
        assertThat(playerStatus(draft, draft.player(0))).isEqualTo("AVAILABLE");

        LiveFixture completed = standardCompletedFixture();
        assertProblem(putUpChosen(completed.token(), completed.id(), completed.player(0)), 409, "AUCTION_NOT_LIVE");
        assertNoOpenLotState(liveState(completed), "COMPLETED", completed, 0, 0, 0, 7);
    }

    @Test
    @Tag("BR-3")
    void unknownAuctionIsNotFound() {
        LiveFixture f = standardLiveFixture();
        assertProblem(putUpChosen(f.token(), unknownAuctionId(), f.player(0)), 404, "AUCTION_NOT_FOUND");
        assertThat(playerStatus(f, f.player(0))).isEqualTo("AVAILABLE");
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void completeIsBlockedWhileAChosenLotIsOpen() {
        LiveFixture f = standardLiveFixture();
        created(putUpChosen(f.token(), f.id(), f.player(2)));
        assertProblem(complete(f.token(), f.id()), 409, "BIDDING_IN_PROGRESS");
    }

    // ------------------------------------------------------------------ BR-4: atomic, one lot under concurrency

    @Test
    @Tag("BR-4")
    void twoSimultaneousPicksOfTheSamePlayerOpenExactlyOneLot() throws Exception {
        LiveFixture f = standardLiveFixture();
        for (int round = 0; round < 3; round++) {
            long p = f.player(round);
            List<Response> rs = together(
                    () -> putUpChosen(f.token(), f.id(), p), () -> putUpChosen(f.token(), f.id(), p));
            Response winner = assertOneWinner(rs, "LOT_ALREADY_OPEN", "PLAYER_NOT_AVAILABLE");
            Map<String, Object> s = stateMap(winner);
            assertThat(lotPlayerIdOf(s)).isEqualTo(p);
            Map<String, Object> live = liveState(f);
            assertThat(lotIdOf(live)).isEqualTo(lotIdOf(s));
            assertCounts(live, 7 - round - 1, 1, 0, round);
            unsold(f.token(), f.id(), lotIdOf(s), 0L).then().statusCode(200);
        }
    }

    @Test
    @Tag("BR-4")
    void twoSimultaneousPicksOfDifferentPlayersOpenExactlyOneLot() throws Exception {
        LiveFixture f = standardLiveFixture();
        for (int round = 0; round < 3; round++) {
            long p = f.player(2 * round);
            long q = f.player(2 * round + 1);
            List<Response> rs = together(
                    () -> putUpChosen(f.token(), f.id(), p), () -> putUpChosen(f.token(), f.id(), q));
            Response winner = assertOneWinner(rs, "LOT_ALREADY_OPEN");
            long won = lotPlayerIdOf(stateMap(winner));
            long lost = won == p ? q : p;
            assertThat(won).isIn(p, q);
            assertThat(playerStatus(f, lost)).isEqualTo("AVAILABLE");
            Map<String, Object> live = liveState(f);
            assertThat(lotPlayerIdOf(live)).isEqualTo(won);
            assertThat(((Number) ((Map<String, Object>) live.get("counts")).get("inBidding")).intValue())
                    .isEqualTo(1);
            unsold(f.token(), f.id(), lotIdOf(live), 0L).then().statusCode(200);
        }
    }

    @Test
    @Tag("BR-4")
    void chosenAndRandomPicksAtTheSameMomentOpenExactlyOneLot() throws Exception {
        LiveFixture f = standardLiveFixture();
        for (int round = 0; round < 3; round++) {
            long p = f.player(round);
            List<Response> rs = together(() -> putUpChosen(f.token(), f.id(), p), () -> putUp(f.token(), f.id()));
            Response winner = assertOneWinner(rs, "LOT_ALREADY_OPEN", "PLAYER_NOT_AVAILABLE");
            Map<String, Object> live = liveState(f);
            assertThat(lotIdOf(live)).isEqualTo(lotIdOf(stateMap(winner)));
            assertThat(((Number) ((Map<String, Object>) live.get("counts")).get("inBidding")).intValue())
                    .isEqualTo(1);
            unsold(f.token(), f.id(), lotIdOf(live), 0L).then().statusCode(200);
        }
    }

    /** Exactly one 201; every other response is a 409 with one of the allowed codes and the live state. */
    private static Response assertOneWinner(List<Response> rs, String... allowedLoserCodes) {
        List<Response> winners = new ArrayList<>();
        for (Response r : rs) {
            if (r.statusCode() == 201) {
                winners.add(r);
            } else {
                assertThat(r.statusCode()).as("loser %s", r.asString()).isEqualTo(409);
                String code = r.path("errorCode");
                assertThat(code).isIn((Object[]) allowedLoserCodes);
                assertConflictWithState(r, code);
            }
        }
        assertThat(winners).as("exactly one 201 among %s", rs.stream().map(Response::statusCode).toList())
                .hasSize(1);
        return winners.get(0);
    }
}
