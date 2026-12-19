package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.CaptaincyTestHelper.CAPTAIN;
import static com.cricketauction.functional.CaptaincyTestHelper.RETAINED;
import static com.cricketauction.functional.CaptaincyTestHelper.VICE;
import static com.cricketauction.functional.CaptaincyTestHelper.assertCaptaincy;
import static com.cricketauction.functional.CaptaincyTestHelper.assertRetainedWith;
import static com.cricketauction.functional.CaptaincyTestHelper.captainBody;
import static com.cricketauction.functional.CaptaincyTestHelper.changePriceOnly;
import static com.cricketauction.functional.CaptaincyTestHelper.changeTo;
import static com.cricketauction.functional.CaptaincyTestHelper.entry;
import static com.cricketauction.functional.CaptaincyTestHelper.retainAs;
import static com.cricketauction.functional.CaptaincyTestHelper.squadCaptaincy;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
import static com.cricketauction.functional.PlayerTestHelper.playerPath;
import static com.cricketauction.functional.PlayerTestHelper.playersPath;
import static com.cricketauction.functional.RetentionTestHelper.assertAvailableNotRetained;
import static com.cricketauction.functional.RetentionTestHelper.assertPurse;
import static com.cricketauction.functional.RetentionTestHelper.release;
import static com.cricketauction.functional.RetentionTestHelper.retain;
import static com.cricketauction.functional.RetentionTestHelper.retainRaw;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-036 (Retained tag: a retained player who is not captain or vice-captain shows captaincy RETAINED) black-box
 * functional tests. Every read goes through HTTP only. Owned by the functional-tester agent.
 */
@Tag("FEAT-036")
class FEAT036RetainedTagFT extends FunctionalTestBase {

    private static final long C_PRICE = 20_000L;
    private static final long V_PRICE = 10_000L;
    private static final long R_PRICE = 5_000L;
    private static final long S_PRICE = 4_000L;
    private static final long BOUGHT_PRICE = 1_000L;

    /** DRAFT fixture: teams A and B accepted, m = 1, M = 5, retention limit 4, ten players. */
    private static Fixture fx() {
        return RetentionTestHelper.fixture(100_000L, 1_000L, 1, 5, 4, 2, 10, true);
    }

    /** Same with a retention limit of 3. */
    private static Fixture fxLimit3() {
        return RetentionTestHelper.fixture(100_000L, 1_000L, 1, 5, 3, 2, 10, true);
    }

    /** Team A retained C (captain), V (vice-captain), R and S (plain; S sent as RETAINED). */
    private record Squad(Fixture f, long c, long v, long r, long s) {
        long a() {
            return f.team(0);
        }
    }

    private static Squad retainFour(Fixture f) {
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), C_PRICE, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), V_PRICE, VICE).then().statusCode(201);
        retain(f.token(), f.id(), a, f.player(2), R_PRICE).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(3), S_PRICE, RETAINED).then().statusCode(201);
        return new Squad(f, f.player(0), f.player(1), f.player(2), f.player(3));
    }

    private static Squad draftSquad() {
        return retainFour(fx());
    }

    /** Starts the auction and sells the first lot to the team at {@code buyerIdx} for the minimum bid. */
    private static long startAndBuy(Fixture f, int buyerIdx) {
        start(f.token(), f.id()).then().statusCode(200);
        Map<String, Object> state = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(state);
        long bought = lotPlayerIdOf(state);
        bid(f.owner(buyerIdx).accessToken(), f.id(), lotId, 0, BOUGHT_PRICE).then().statusCode(200);
        sold(f.token(), f.id(), lotId, 1).then().statusCode(200);
        return bought;
    }

    private static List<Map<String, Object>> list(String token, Fixture f) {
        Response response = authed(token).get(playersPath(f.id()));
        assertThat(response.statusCode()).as("list %s", response.asString()).isEqualTo(200);
        return response.path("$");
    }

    private static Map<Long, Map<String, Object>> byId(List<Map<String, Object>> items) {
        Map<Long, Map<String, Object>> map = new HashMap<>();
        for (Map<String, Object> p : items) {
            map.put(((Number) p.get("id")).longValue(), p);
        }
        return map;
    }

    private static Map<String, Object> detail(String token, Fixture f, long playerId) {
        Response response = authed(token).get(playerPath(f.id(), playerId));
        assertThat(response.statusCode()).as("detail %s", response.asString()).isEqualTo(200);
        return response.path("$");
    }

    private static void assertTag(Map<String, Object> p, boolean retained, String captaincy) {
        assertThat(p.get("retained")).as("retained of %s", p).isEqualTo(retained);
        assertCaptaincy(p, captaincy);
    }

    private static List<Map<String, Object>> resultsPlayers(String token, Fixture f) {
        Response response = authed(token).get(AUCTIONS + "/" + f.id() + "/results/players");
        assertThat(response.statusCode()).as("results %s", response.asString()).isEqualTo(200);
        return response.path("items");
    }

    // ---------------------------------------------------------------- AC-1, AC-9, BR-6: player list

    @Test
    @Tag("AC-1")
    @Tag("AC-9")
    @Tag("BR-1")
    @Tag("BR-2")
    @Tag("BR-6")
    void listShowsRetainedForPlainRetainedPlayersToEveryCaller() {
        Squad q = draftSquad();
        Fixture f = q.f();
        TestUser otherAuctioneer = freshAuctioneer();
        for (String token : new String[] {null, f.token(), f.owner(0).accessToken(), f.owner(1).accessToken(),
            otherAuctioneer.accessToken()}) {
            Map<Long, Map<String, Object>> items = byId(list(token, f));
            assertThat(items).hasSize(10);
            assertTag(items.get(q.c()), true, CAPTAIN);
            assertTag(items.get(q.v()), true, VICE);
            assertTag(items.get(q.r()), true, RETAINED);
            assertTag(items.get(q.s()), true, RETAINED);
            // every other player is not retained and carries the key as null
            for (int i = 4; i < 10; i++) {
                assertTag(items.get(f.player(i)), false, null);
            }
        }
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void everyPlainRetainedPlayerOfOneTeamShowsRetainedNotOnlyTheFirst() {
        Fixture f = fx();
        long a = f.team(0);
        for (int i = 0; i < 4; i++) {
            retain(f.token(), f.id(), a, f.player(i), 1_000L + i * 1_000L).then().statusCode(201);
        }
        Map<Long, Map<String, Object>> items = byId(list(f.token(), f));
        for (int i = 0; i < 4; i++) {
            assertTag(items.get(f.player(i)), true, RETAINED);
        }
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void retainedPlayersOfAnotherTeamShowRetainedToo() {
        Fixture f = fx();
        retainAs(f.token(), f, f.team(0), f.player(0), 1_000L, CAPTAIN).then().statusCode(201);
        retain(f.token(), f.id(), f.team(1), f.player(1), 1_000L).then().statusCode(201);
        Map<Long, Map<String, Object>> items = byId(list(null, f));
        assertTag(items.get(f.player(0)), true, CAPTAIN);
        assertTag(items.get(f.player(1)), true, RETAINED);
    }

    // ---------------------------------------------------------------- AC-2: detail

    @Test
    @Tag("AC-2")
    @Tag("AC-9")
    @Tag("BR-6")
    void detailOfAPlainRetainedPlayerShowsRetained() {
        Squad q = draftSquad();
        Fixture f = q.f();
        for (String token : new String[] {null, f.token(), f.owner(0).accessToken(), f.owner(1).accessToken()}) {
            assertTag(detail(token, f, q.r()), true, RETAINED);
            assertTag(detail(token, f, q.s()), true, RETAINED);
            assertTag(detail(token, f, q.c()), true, CAPTAIN);
            assertTag(detail(token, f, q.v()), true, VICE);
            assertTag(detail(token, f, f.player(5)), false, null);
        }
    }

    // ---------------------------------------------------------------- AC-3: team squad LIVE and COMPLETED

    @Test
    @Tag("AC-3")
    @Tag("AC-7")
    @Tag("AC-9")
    @Tag("BR-3")
    void liveSquadShowsRetainedAndABoughtPlayerHasNoTag() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 0);
        for (String token : new String[] {null, f.token(), f.owner(0).accessToken(), f.owner(1).accessToken()}) {
            List<Map<String, Object>> squad = authed(token)
                    .queryParam("soldTeamId", q.a())
                    .get(playersPath(f.id()))
                    .then()
                    .statusCode(200)
                    .extract()
                    .path("$");
            Map<Long, Map<String, Object>> items = byId(squad);
            assertThat(items.keySet()).containsExactlyInAnyOrder(q.c(), q.v(), q.r(), q.s(), bought);
            assertTag(items.get(q.c()), true, CAPTAIN);
            assertTag(items.get(q.v()), true, VICE);
            assertTag(items.get(q.r()), true, RETAINED);
            assertTag(items.get(q.s()), true, RETAINED);
            assertTag(items.get(bought), false, null);
        }
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-6")
    void completedSquadKeepsTheRetainedTag() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 0);
        complete(f.token(), f.id()).then().statusCode(200);
        Map<Long, String> squad = squadCaptaincy(null, f, q.a());
        assertThat(squad)
                .containsOnly(entry(q.c(), CAPTAIN), entry(q.v(), VICE), entry(q.r(), RETAINED),
                        entry(q.s(), RETAINED), entry(bought, null));
    }

    @Test
    @Tag("AC-3")
    void squadOfTheOtherTeamHoldsOnlyItsOwnPlayersAndNoRetainedTag() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 1);
        assertThat(squadCaptaincy(null, f, f.team(1))).containsOnly(entry(bought, null));
        assertThat(squadCaptaincy(null, f, q.a()).values()).containsExactlyInAnyOrder(CAPTAIN, VICE, RETAINED, RETAINED);
    }

    // ---------------------------------------------------------------- AC-4, AC-9: retain

    @Test
    @Tag("AC-4")
    @Tag("AC-9")
    @Tag("BR-1")
    void retainWithoutCaptaincyAnswersRetained() {
        Fixture f = fx();
        long a = f.team(0);
        // explicit null
        assertRetainedWith(retainAs(f.token(), f, a, f.player(0), 3_000L, null), 201, f.player(0), a, 3_000L, RETAINED);
        // key omitted
        Map<String, Object> body = captainBody(f.player(1), 4_000L, null);
        body.remove("captaincy");
        assertRetainedWith(retainRaw(f.token(), f.id(), a, body), 201, f.player(1), a, 4_000L, RETAINED);
        assertTag(detail(null, f, f.player(0)), true, RETAINED);
        assertTag(detail(null, f, f.player(1)), true, RETAINED);
    }

    @Test
    @Tag("AC-4")
    void retainWithCaptainStillAnswersCaptain() {
        Fixture f = fx();
        long a = f.team(0);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(0), 3_000L, CAPTAIN), 201, f.player(0), a, 3_000L, CAPTAIN);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 3_000L, VICE), 201, f.player(1), a, 3_000L, VICE);
    }

    // ---------------------------------------------------------------- AC-5: change

    @Test
    @Tag("AC-5")
    @Tag("AC-9")
    @Tag("BR-4")
    void changingRToCaptainAndBackToNullShowsRetainedAgain() {
        Fixture f = fx();
        long a = f.team(0);
        long r = f.player(0);
        retain(f.token(), f.id(), a, r, 3_000L).then().statusCode(201);

        assertRetainedWith(changeTo(f.token(), f, a, r, 3_000L, CAPTAIN), 200, r, a, 3_000L, CAPTAIN);
        assertTag(detail(null, f, r), true, CAPTAIN);

        assertRetainedWith(changeTo(f.token(), f, a, r, 3_000L, null), 200, r, a, 3_000L, RETAINED);
        assertTag(detail(null, f, r), true, RETAINED);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(r, RETAINED));
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-4")
    void changingToViceCaptainAndBackShowsRetainedAgain() {
        Fixture f = fx();
        long a = f.team(0);
        long r = f.player(0);
        retain(f.token(), f.id(), a, r, 3_000L).then().statusCode(201);
        assertRetainedWith(changeTo(f.token(), f, a, r, 3_000L, VICE), 200, r, a, 3_000L, VICE);
        assertRetainedWith(changeTo(f.token(), f, a, r, 3_000L, null), 200, r, a, 3_000L, RETAINED);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-4")
    void priceOnlyChangeKeepsTheShownValue() {
        Fixture f = fx();
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 3_000L).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 3_000L, CAPTAIN).then().statusCode(201);

        Map<String, Object> plain = changePriceOnly(f.token(), f, a, f.player(0), 6_000L).then().statusCode(200)
                .extract().path("$");
        assertRetainedWith(plain, f.player(0), a, 6_000L, RETAINED);
        Map<String, Object> captain = changePriceOnly(f.token(), f, a, f.player(1), 7_000L).then().statusCode(200)
                .extract().path("$");
        assertRetainedWith(captain, f.player(1), a, 7_000L, CAPTAIN);
        assertTag(detail(null, f, f.player(0)), true, RETAINED);
        assertTag(detail(null, f, f.player(1)), true, CAPTAIN);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-4")
    void clearingAViceCaptainWithNullShowsRetained() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, VICE).then().statusCode(201);
        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 3_000L, null), 200, f.player(0), a, 3_000L, RETAINED);
    }

    // ---------------------------------------------------------------- AC-6: release

    @Test
    @Tag("AC-6")
    @Tag("BR-4")
    void releasedPlainRetainedPlayerIsAvailableWithNoTag() {
        Fixture f = fx();
        long a = f.team(0);
        long r = f.player(0);
        retain(f.token(), f.id(), a, r, 3_000L).then().statusCode(201);
        assertTag(detail(null, f, r), true, RETAINED);

        release(f.token(), f.id(), a, r).then().statusCode(204);

        Map<String, Object> p = detail(null, f, r);
        assertThat(p.get("status")).isEqualTo("AVAILABLE");
        assertTag(p, false, null);
        assertAvailableNotRetained(f, r);
        assertThat(squadCaptaincy(f, a)).isEmpty();
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-4")
    void releasedCaptainAndViceCaptainShowNullToo() {
        Squad q = draftSquad();
        Fixture f = q.f();
        release(f.token(), f.id(), q.a(), q.c()).then().statusCode(204);
        release(f.token(), f.id(), q.a(), q.v()).then().statusCode(204);
        assertTag(detail(null, f, q.c()), false, null);
        assertTag(detail(null, f, q.v()), false, null);
        assertThat(squadCaptaincy(f, q.a()).values()).containsExactlyInAnyOrder(RETAINED, RETAINED);
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-4")
    void aReleasedPlayerRetainedAgainShowsRetainedAgain() {
        Fixture f = fx();
        long a = f.team(0);
        long r = f.player(0);
        retain(f.token(), f.id(), a, r, 3_000L).then().statusCode(201);
        release(f.token(), f.id(), a, r).then().statusCode(204);
        assertRetainedWith(retain(f.token(), f.id(), f.team(1), r, 3_000L), 201, r, f.team(1), 3_000L, RETAINED);
    }

    // ---------------------------------------------------------------- AC-7: not retained players

    @Test
    @Tag("AC-7")
    @Tag("AC-9")
    @Tag("BR-3")
    @SuppressWarnings("unchecked")
    void availableUnsoldAndBoughtPlayersCarryNoTag() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 0);
        Map<String, Object> opened = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long unsoldId = lotPlayerIdOf(opened);
        long version = ((Number) ((Map<String, Object>) opened.get("lot")).get("version")).longValue();
        unsold(f.token(), f.id(), lotIdOf(opened), version).then().statusCode(200);

        for (String token : new String[] {null, f.token(), f.owner(0).accessToken()}) {
            Map<Long, Map<String, Object>> items = byId(list(token, f));
            assertThat(items.get(unsoldId).get("status")).isEqualTo("UNSOLD");
            assertTag(items.get(unsoldId), false, null);
            assertTag(items.get(bought), false, null);
            assertThat(items.get(bought).get("status")).isEqualTo("SOLD");
            long available = items.values().stream()
                    .filter(p -> "AVAILABLE".equals(p.get("status")))
                    .peek(p -> assertTag(p, false, null))
                    .count();
            assertThat(available).isGreaterThan(0);
            assertTag(detail(token, f, unsoldId), false, null);
            assertTag(detail(token, f, bought), false, null);
        }
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-3")
    void squadOfAUnsoldOrNeverBoughtPlayerDoesNotExistButBoughtOneHasNoTag() {
        Fixture f = fx();
        long bought = startAndBuy(f, 1);
        assertThat(squadCaptaincy(null, f, f.team(1))).containsOnly(entry(bought, null));
        assertThat(squadCaptaincy(null, f, f.team(0))).isEmpty();
    }

    // ---------------------------------------------------------------- AC-8: captain slots unchanged

    @Test
    @Tag("AC-8")
    @Tag("BR-2")
    @Tag("BR-7")
    void changingRToCaptainOrViceWhileTheSlotIsTakenStaysCaptaincyTaken() {
        Fixture f = fxLimit3();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 3_000L, VICE).then().statusCode(201);
        retain(f.token(), f.id(), a, f.player(2), 3_000L).then().statusCode(201);

        assertProblem(changeTo(f.token(), f, a, f.player(2), 3_000L, CAPTAIN), 409, "CAPTAINCY_TAKEN");
        assertProblem(changeTo(f.token(), f, a, f.player(2), 3_000L, VICE), 409, "CAPTAINCY_TAKEN");

        assertTag(detail(null, f, f.player(2)), true, RETAINED);
        assertThat(squadCaptaincy(f, a))
                .containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), VICE), entry(f.player(2), RETAINED));
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-7")
    void retentionLimitIsUnchangedAndRetainedHasNoLimitOfItsOwn() {
        Fixture f = fxLimit3();
        long a = f.team(0);
        for (int i = 0; i < 3; i++) {
            retainAs(f.token(), f, a, f.player(i), 2_000L, RETAINED).then().statusCode(201);
        }
        assertProblem(retainAs(f.token(), f, a, f.player(3), 2_000L, RETAINED), 409, "RETENTION_LIMIT_REACHED");
        assertAvailableNotRetained(f, f.player(3));
        assertThat(squadCaptaincy(f, a).values()).containsExactly(RETAINED, RETAINED, RETAINED);
    }

    // ---------------------------------------------------------------- AC-9: key always present

    @Test
    @Tag("AC-9")
    void captaincyKeyIsPresentInEveryPlayerResponse() {
        Fixture f = fx();
        long a = f.team(0);
        assertCaptaincy(retainAs(f.token(), f, a, f.player(0), 3_000L, null).then().statusCode(201).extract().path("$"),
                RETAINED);
        assertCaptaincy(changeTo(f.token(), f, a, f.player(0), 3_000L, CAPTAIN).then().statusCode(200).extract().path("$"),
                CAPTAIN);
        assertCaptaincy(changeTo(f.token(), f, a, f.player(0), 3_000L, null).then().statusCode(200).extract().path("$"),
                RETAINED);
        for (Map<String, Object> p : list(null, f)) {
            assertThat(p).as("list item %s", p).containsKey("captaincy");
        }
        for (Map<String, Object> p : authed(null).queryParam("soldTeamId", a).get(playersPath(f.id()))
                .then().statusCode(200).extract().<List<Map<String, Object>>>path("$")) {
            assertThat(p).as("squad item %s", p).containsKey("captaincy");
        }
        assertThat(detail(null, f, f.player(5))).containsKey("captaincy");
    }

    // ---------------------------------------------------------------- AC-10: results

    @Test
    @Tag("AC-10")
    @Tag("BR-8")
    @SuppressWarnings("unchecked")
    void resultsPlayersShowRetainedForPlainRetainedAndNothingForABoughtPlayer() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 0);
        complete(f.token(), f.id()).then().statusCode(200);

        for (String token : new String[] {null, f.token(), f.owner(1).accessToken()}) {
            Map<Long, Map<String, Object>> items = new HashMap<>();
            for (Map<String, Object> item : resultsPlayers(token, f)) {
                items.put(((Number) item.get("playerId")).longValue(), item);
            }
            assertThat(items.get(q.c()).get("captaincy")).isEqualTo(CAPTAIN);
            assertThat(items.get(q.v()).get("captaincy")).isEqualTo(VICE);
            assertThat(items.get(q.r()).get("captaincy")).isEqualTo(RETAINED);
            assertThat(items.get(q.r()).get("retained")).isEqualTo(true);
            assertThat(items.get(q.s()).get("captaincy")).isEqualTo(RETAINED);
            assertThat(items.get(q.s()).get("retained")).isEqualTo(true);
            assertThat(items.get(bought)).doesNotContainKeys("retained", "captaincy");
            // a player nobody bought is not retained either: no keys
            for (int i = 4; i < 10; i++) {
                long id = f.player(i);
                if (id != bought) {
                    assertThat(items.get(id)).as("item %d", id).doesNotContainKeys("retained", "captaincy");
                }
            }
        }
    }

    @Test
    @Tag("AC-10")
    @Tag("BR-8")
    void mvpItemsNeverShowRetainedForABoughtPlayerAndTagRetainedOnesWhenListed() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 0);
        complete(f.token(), f.id()).then().statusCode(200);
        Response response = authed(null).get(AUCTIONS + "/" + f.id() + "/results/mvp");
        assertThat(response.statusCode()).as("mvp %s", response.asString()).isEqualTo(200);
        List<Map<String, Object>> items = response.path("items");
        boolean sawBought = false;
        for (Map<String, Object> item : items) {
            long id = ((Number) item.get("playerId")).longValue();
            if (id == bought) {
                sawBought = true;
                assertThat(item).doesNotContainKeys("retained", "captaincy");
            } else if (id == q.c()) {
                assertThat(item.get("captaincy")).isEqualTo(CAPTAIN);
            } else if (id == q.v()) {
                assertThat(item.get("captaincy")).isEqualTo(VICE);
            } else if (id == q.r() || id == q.s()) {
                assertThat(item.get("captaincy")).isEqualTo(RETAINED);
                assertThat(item.get("retained")).isEqualTo(true);
            } else {
                assertThat(item).doesNotContainKey("captaincy");
            }
        }
        assertThat(sawBought).as("the bought player is in the MVP list").isTrue();
    }

    // ---------------------------------------------------------------- AC-11: player card

    @Test
    @Tag("AC-11")
    @Tag("BR-8")
    void cardOfAPlainRetainedPlayerShowsRetainedAndNotRetainedCardsHaveNeitherKey() {
        Squad q = draftSquad();
        Fixture f = q.f();
        long bought = startAndBuy(f, 0);
        complete(f.token(), f.id()).then().statusCode(200);

        for (String token : new String[] {null, f.token(), f.owner(0).accessToken()}) {
            Map<String, Object> rCard = getCard(token, f.id(), q.r()).then().statusCode(200).extract().path("$");
            assertThat(rCard.get("retained")).isEqualTo(true);
            assertThat(rCard.get("captaincy")).isEqualTo(RETAINED);
            Map<String, Object> sCard = getCard(token, f.id(), q.s()).then().statusCode(200).extract().path("$");
            assertThat(sCard.get("captaincy")).isEqualTo(RETAINED);
            Map<String, Object> cCard = getCard(token, f.id(), q.c()).then().statusCode(200).extract().path("$");
            assertThat(cCard.get("captaincy")).isEqualTo(CAPTAIN);
            Map<String, Object> boughtCard = getCard(token, f.id(), bought).then().statusCode(200).extract().path("$");
            assertThat(boughtCard).doesNotContainKeys("retained", "captaincy");
            Map<String, Object> neverSold =
                    getCard(token, f.id(), f.player(8)).then().statusCode(200).extract().path("$");
            assertThat(neverSold).doesNotContainKeys("retained", "captaincy");
        }
    }

    // ---------------------------------------------------------------- AC-12: send RETAINED on retain

    @Test
    @Tag("AC-12")
    @Tag("BR-9")
    void retainWithRetainedIsAPlainRetentionAndDebitsThePurse() {
        Fixture f = fx();
        long a = f.team(0);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(0), 12_000L, RETAINED), 201, f.player(0), a, 12_000L,
                RETAINED);
        assertTag(detail(null, f, f.player(0)), true, RETAINED);
        start(f.token(), f.id()).then().statusCode(200);
        assertPurse(f, a, 12_000L, 88_000L, 1);
    }

    @Test
    @Tag("AC-12")
    @Tag("BR-9")
    void retainWithRetainedSucceedsWhileCaptainAndViceCaptainAreTaken() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 3_000L, VICE).then().statusCode(201);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(2), 3_000L, RETAINED), 201, f.player(2), a, 3_000L,
                RETAINED);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(3), 3_000L, RETAINED), 201, f.player(3), a, 3_000L,
                RETAINED);
        // the captain and the vice-captain are untouched
        assertThat(squadCaptaincy(f, a))
                .containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), VICE), entry(f.player(2), RETAINED),
                        entry(f.player(3), RETAINED));
    }

    @Test
    @Tag("AC-12")
    @Tag("BR-9")
    void retainWithRetainedDoesNotTakeAnyCaptainSlot() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, RETAINED).then().statusCode(201);
        // both slots are still free
        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 3_000L, CAPTAIN), 201, f.player(1), a, 3_000L, CAPTAIN);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(2), 3_000L, VICE), 201, f.player(2), a, 3_000L, VICE);
    }

    @Test
    @Tag("AC-12")
    @Tag("BR-9")
    void invalidCaptaincyValuesOnRetainAreRefusedAndRetainNothing() {
        Fixture f = fx();
        long a = f.team(0);
        for (String bad : new String[] {"retained", "Retained", "captain", "vice_captain", "", " ", " RETAINED",
            "RETAINED ", "OTHER"}) {
            RetentionTestHelper.assertValidationFailed(retainAs(f.token(), f, a, f.player(0), 3_000L, bad));
        }
        assertAvailableNotRetained(f, f.player(0));
        assertThat(squadCaptaincy(f, a)).isEmpty();
    }

    // ---------------------------------------------------------------- AC-13: send RETAINED on change

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void changingTheCaptainWithRetainedClearsTheBadgeAndFreesTheSlot() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 3_000L, null).then().statusCode(201);
        assertProblem(changeTo(f.token(), f, a, f.player(1), 3_000L, CAPTAIN), 409, "CAPTAINCY_TAKEN");

        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 3_000L, RETAINED), 200, f.player(0), a, 3_000L,
                RETAINED);
        assertTag(detail(null, f, f.player(0)), true, RETAINED);

        assertRetainedWith(changeTo(f.token(), f, a, f.player(1), 3_000L, CAPTAIN), 200, f.player(1), a, 3_000L, CAPTAIN);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), RETAINED), entry(f.player(1), CAPTAIN));
    }

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void changingTheViceCaptainWithRetainedFreesTheViceSlot() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, VICE).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 3_000L, null).then().statusCode(201);
        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 3_000L, RETAINED), 200, f.player(0), a, 3_000L,
                RETAINED);
        assertRetainedWith(changeTo(f.token(), f, a, f.player(1), 3_000L, VICE), 200, f.player(1), a, 3_000L, VICE);
    }

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void changingAPlainRetainedPlayerWithRetainedKeepsItRetained() {
        Fixture f = fx();
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 3_000L).then().statusCode(201);
        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 5_000L, RETAINED), 200, f.player(0), a, 5_000L,
                RETAINED);
    }

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void invalidCaptaincyValuesOnChangeAreRefusedAndChangeNothing() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, CAPTAIN).then().statusCode(201);
        retain(f.token(), f.id(), a, f.player(1), 3_000L).then().statusCode(201);
        for (String bad : new String[] {"captain", "retained", "Retained", "vice_captain", "", " ", " RETAINED",
            "OTHER"}) {
            RetentionTestHelper.assertValidationFailed(changeTo(f.token(), f, a, f.player(0), 9_000L, bad));
            RetentionTestHelper.assertValidationFailed(changeTo(f.token(), f, a, f.player(1), 9_000L, bad));
        }
        // nothing changed: badge and price
        assertRetainedWith(detail(null, f, f.player(0)), f.player(0), a, 3_000L, CAPTAIN);
        assertRetainedWith(detail(null, f, f.player(1)), f.player(1), a, 3_000L, RETAINED);
    }

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void aNumberAsCaptaincyIsRefusedAndChangesNothing() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, CAPTAIN).then().statusCode(201);
        Response response = changeTo(f.token(), f, a, f.player(0), 9_000L, 5);
        assertThat(response.statusCode()).as("number: %s", response.asString()).isEqualTo(400);
        assertRetainedWith(detail(null, f, f.player(0)), f.player(0), a, 3_000L, CAPTAIN);
    }

    // ---------------------------------------------------------------- BR-10 and edge cases

    @Test
    @Tag("BR-10")
    void retainedCannotBeSentForAPlayerThatIsNotRetained() {
        Fixture f = fx();
        long a = f.team(0);
        assertProblem(changeTo(f.token(), f, a, f.player(0), 3_000L, RETAINED), 404, "PLAYER_NOT_FOUND");
        assertProblem(changeTo(f.token(), f, a, f.player(0), 3_000L, null), 404, "PLAYER_NOT_FOUND");
        assertAvailableNotRetained(f, f.player(0));
        assertTag(detail(null, f, f.player(0)), false, null);
    }

    @Test
    @Tag("BR-10")
    void aPlayerRetainedByAnotherTeamCannotBeChangedThroughThisTeam() {
        Fixture f = fx();
        retain(f.token(), f.id(), f.team(0), f.player(0), 3_000L).then().statusCode(201);
        assertProblem(changeTo(f.token(), f, f.team(1), f.player(0), 3_000L, RETAINED), 404, "PLAYER_NOT_FOUND");
        assertTag(detail(null, f, f.player(0)), true, RETAINED);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-9")
    void retainedOnRetainWithoutATokenIsUnauthenticatedAndRetainsNothing() {
        Fixture f = fx();
        assertProblem(retainAs(null, f, f.team(0), f.player(0), 3_000L, RETAINED), 401, "UNAUTHENTICATED");
        assertProblem(retainAs("not-a-jwt", f, f.team(0), f.player(0), 3_000L, RETAINED), 401, "UNAUTHENTICATED");
        assertAvailableNotRetained(f, f.player(0));
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-9")
    void retainedOnRetainByAnotherAuctioneerOrAnOwnerIsRefused() {
        Fixture f = fx();
        retain(f.token(), f.id(), f.team(0), f.player(0), 3_000L).then().statusCode(201);
        TestUser other = freshAuctioneer();
        for (String token : new String[] {other.accessToken(), f.owner(0).accessToken()}) {
            assertProblem(retainAs(token, f, f.team(0), f.player(1), 3_000L, RETAINED), 403, "NOT_AUCTION_OWNER");
            assertProblem(changeTo(token, f, f.team(0), f.player(0), 3_000L, RETAINED), 403, "NOT_AUCTION_OWNER");
        }
        assertAvailableNotRetained(f, f.player(1));
        assertTag(detail(null, f, f.player(0)), true, RETAINED);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-9")
    void retainedOnRetainOrChangeAfterTheAuctionStartedIsLocked() {
        Fixture f = fx();
        retainAs(f.token(), f, f.team(0), f.player(0), 3_000L, CAPTAIN).then().statusCode(201);
        start(f.token(), f.id()).then().statusCode(200);
        assertProblem(retainAs(f.token(), f, f.team(0), f.player(1), 3_000L, RETAINED), 409, "AUCTION_LOCKED");
        assertProblem(changeTo(f.token(), f, f.team(0), f.player(0), 3_000L, RETAINED), 409, "AUCTION_LOCKED");
        assertTag(detail(null, f, f.player(0)), true, CAPTAIN);
        assertTag(detail(null, f, f.player(1)), false, null);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-9")
    void twoRetainsWithRetainedAtTheSameTimeBothSucceed() throws Exception {
        Fixture f = fx();
        long a = f.team(0);
        List<Response> responses = together(
                () -> retainAs(f.token(), f, a, f.player(0), 3_000L, RETAINED),
                () -> retainAs(f.token(), f, a, f.player(1), 3_000L, RETAINED));
        assertThat(responses.stream().map(Response::statusCode).toList()).containsExactly(201, 201);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), RETAINED), entry(f.player(1), RETAINED));
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-9")
    void repeatingARetainWithRetainedForTheSamePlayerIsRefusedAndKeepsTheTag() {
        Fixture f = fx();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 3_000L, RETAINED).then().statusCode(201);
        assertProblem(retainAs(f.token(), f, a, f.player(0), 3_000L, RETAINED), 409, "PLAYER_NOT_AVAILABLE");
        assertTag(detail(null, f, f.player(0)), true, RETAINED);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), RETAINED));
    }
}
