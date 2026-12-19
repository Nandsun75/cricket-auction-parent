package com.cricketauction.functional;

import static com.cricketauction.functional.CaptaincyTestHelper.CAPTAIN;
import static com.cricketauction.functional.CaptaincyTestHelper.RETAINED;
import static com.cricketauction.functional.CaptaincyTestHelper.VICE;
import static com.cricketauction.functional.CaptaincyTestHelper.assertPlayerCaptaincy;
import static com.cricketauction.functional.CaptaincyTestHelper.assertRetainedWith;
import static com.cricketauction.functional.CaptaincyTestHelper.changeTo;
import static com.cricketauction.functional.CaptaincyTestHelper.entry;
import static com.cricketauction.functional.CaptaincyTestHelper.retainAs;
import static com.cricketauction.functional.CaptaincyTestHelper.squadCaptaincy;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
import static com.cricketauction.functional.RetentionTestHelper.assertAvailableNotRetained;
import static com.cricketauction.functional.RetentionTestHelper.assertPurse;
import static com.cricketauction.functional.RetentionTestHelper.fixture;
import static com.cricketauction.functional.RetentionTestHelper.player;
import static com.cricketauction.functional.RetentionTestHelper.release;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-028 (Captain and vice-captain among retained players) black-box functional tests for the lock (AC-5), the
 * badge in the squads, results and card (BR-5), auth, not-found and concurrency. Results and the card carry
 * {@code captaincy} only when set; player and squad responses always carry it.
 */
@Tag("FEAT-028")
class FEAT028LocksAccessAndShapeFT extends FunctionalTestBase {

    /** Two accepted teams, m = 1, M = 2, limit 2, budget 100,000, minBid 1,000; the given number of players. */
    private static Fixture startable(int players) {
        return RetentionTestHelper.fixture(100_000L, 1_000L, 1, 2, 2, 2, players, true);
    }

    /** A LIVE auction where A retained p0 as captain at 20,000 and p1 plain at 10,000 (R = 3, 1 still needed). */
    private static Fixture liveWithCaptain() {
        Fixture f = startable(5);
        retainAs(f.token(), f, f.team(0), f.player(0), 20_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, f.team(0), f.player(1), 10_000L, null).then().statusCode(201);
        start(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    private static void assertLockedAndUnchanged(Fixture f) {
        long a = f.team(0);
        // B has no captain, A's captain is taken, the captain is cleared or moved: all locked
        assertProblem(retainAs(f.token(), f, f.team(1), f.player(2), 1_000L, CAPTAIN), 409, "AUCTION_LOCKED");
        assertProblem(retainAs(f.token(), f, f.team(1), f.player(2), 1_000L, VICE), 409, "AUCTION_LOCKED");
        assertProblem(retainAs(f.token(), f, a, f.player(2), 1_000L, CAPTAIN), 409, "AUCTION_LOCKED");
        assertProblem(changeTo(f.token(), f, a, f.player(0), 20_000L, null), 409, "AUCTION_LOCKED");
        assertProblem(changeTo(f.token(), f, a, f.player(0), 20_000L, VICE), 409, "AUCTION_LOCKED");
        assertProblem(changeTo(f.token(), f, a, f.player(1), 10_000L, VICE), 409, "AUCTION_LOCKED");
        assertProblem(changeTo(f.token(), f, a, f.player(1), 10_000L, CAPTAIN), 409, "AUCTION_LOCKED");
        assertProblem(release(f.token(), f.id(), a, f.player(0)), 409, "AUCTION_LOCKED");

        assertRetainedWith(player(f, f.player(0)), f.player(0), a, 20_000L, CAPTAIN);
        assertRetainedWith(player(f, f.player(1)), f.player(1), a, 10_000L, RETAINED);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), RETAINED));
        assertThat(squadCaptaincy(f, f.team(1))).isEmpty();
        assertPurse(f, a, 30_000L, 70_000L, 2);
        assertPurse(f, f.team(1), 0L, 100_000L, 0);
    }

    // ---------------------------------------------------------------- AC-5

    @Test
    @Tag("AC-5")
    @Tag("BR-4")
    void liveAuctionRefusesEveryCaptaincyChange() {
        Fixture f = liveWithCaptain();
        assertLockedAndUnchanged(f);
        assertThat(player(f, f.player(2)).get("status")).isEqualTo("AVAILABLE");
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-4")
    void completedAuctionRefusesEveryCaptaincyChange() {
        Fixture f = liveWithCaptain();
        complete(f.token(), f.id()).then().statusCode(200);
        assertLockedAndUnchanged(f);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-1")
    void captainsPriceShowsInThePurseOnceLive() {
        Fixture f = liveWithCaptain();
        assertPurse(f, f.team(0), 30_000L, 70_000L, 2);
        assertPlayerCaptaincy(f, f.player(0), CAPTAIN);
        assertThat(squadCaptaincy(f, f.team(0)).get(f.player(0))).isEqualTo(CAPTAIN);
    }

    // ---------------------------------------------------------------- BR-5: results and card

    @Test
    @Tag("AC-1")
    @Tag("BR-5")
    @SuppressWarnings("unchecked")
    void resultsAndCardShowTheBadgeOnlyWhenSet() {
        Fixture f = startable(4);
        long a = f.team(0);
        long b = f.team(1);
        retainAs(f.token(), f, a, f.player(0), 50_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 20_000L, VICE).then().statusCode(201);
        retainAs(f.token(), f, b, f.player(2), 30_000L, null).then().statusCode(201);
        start(f.token(), f.id()).then().statusCode(200);
        complete(f.token(), f.id()).then().statusCode(200);

        List<Map<String, Object>> items = authed(null)
                .get(AuctionTestHelper.AUCTIONS + "/" + f.id() + "/results/players")
                .then()
                .statusCode(200)
                .extract()
                .path("items");
        assertThat(items).hasSize(4);
        for (Map<String, Object> item : items) {
            long id = ((Number) item.get("playerId")).longValue();
            if (id == f.player(0)) {
                assertThat(item.get("captaincy")).isEqualTo(CAPTAIN);
            } else if (id == f.player(1)) {
                assertThat(item.get("captaincy")).isEqualTo(VICE);
            } else if (id == f.player(2)) {
                assertThat(item.get("captaincy")).isEqualTo(RETAINED);
                assertThat(item.get("retained")).isEqualTo(true);
            } else {
                assertThat(item).as("item %d", id).doesNotContainKey("captaincy");
            }
        }

        Map<String, Object> captainCard = getCard(null, f.id(), f.player(0)).then().statusCode(200).extract().path("$");
        assertThat(captainCard.get("captaincy")).isEqualTo(CAPTAIN);
        assertThat(captainCard.get("retained")).isEqualTo(true);
        assertThat(((Number) captainCard.get("soldPrice")).longValue()).isEqualTo(50_000L);
        Map<String, Object> viceCard = getCard(null, f.id(), f.player(1)).then().statusCode(200).extract().path("$");
        assertThat(viceCard.get("captaincy")).isEqualTo(VICE);
        Map<String, Object> plainCard =
                getCard(null, f.id(), f.player(2)).then().statusCode(200).extract().path("$");
        assertThat(plainCard.get("captaincy")).isEqualTo(RETAINED);
        assertThat(plainCard.get("retained")).isEqualTo(true);
        Map<String, Object> notRetainedCard =
                getCard(null, f.id(), f.player(3)).then().statusCode(200).extract().path("$");
        assertThat(notRetainedCard).doesNotContainKey("captaincy");

        // squads after completion keep the badges (always present)
        assertThat(squadCaptaincy(null, f, a)).containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), VICE));
        assertThat(squadCaptaincy(null, f, b)).containsOnly(entry(f.player(2), RETAINED));
    }

    @Test
    @Tag("BR-5")
    void aClearedBadgeDisappearsFromResultsAndCard() {
        Fixture f = startable(3);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        changeTo(f.token(), f, a, f.player(0), 10_000L, null).then().statusCode(200);
        start(f.token(), f.id()).then().statusCode(200);
        complete(f.token(), f.id()).then().statusCode(200);

        Map<String, Object> card = getCard(null, f.id(), f.player(0)).then().statusCode(200).extract().path("$");
        assertThat(card.get("captaincy")).isEqualTo(RETAINED);
        assertThat(card.get("retained")).isEqualTo(true);
    }

    // ---------------------------------------------------------------- auth

    @Test
    @Tag("EDGE")
    void callsWithoutATokenAreUnauthenticated() {
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, null).then().statusCode(201);

        assertProblem(retainAs(null, f, a, f.player(1), 10_000L, CAPTAIN), 401, "UNAUTHENTICATED");
        assertProblem(changeTo(null, f, a, f.player(0), 10_000L, CAPTAIN), 401, "UNAUTHENTICATED");
        assertProblem(retainAs("not-a-jwt", f, a, f.player(1), 10_000L, CAPTAIN), 401, "UNAUTHENTICATED");

        assertAvailableNotRetained(f, f.player(1));
        assertPlayerCaptaincy(f, f.player(0), RETAINED);
    }

    @Test
    @Tag("EDGE")
    void onlyTheAuctionOwnerMaySetCaptaincy() {
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, null).then().statusCode(201);
        TestUser otherAuctioneer = freshAuctioneer();

        for (String token : new String[] {otherAuctioneer.accessToken(), f.owner(0).accessToken()}) {
            assertProblem(retainAs(token, f, a, f.player(1), 10_000L, CAPTAIN), 403, "NOT_AUCTION_OWNER");
            assertProblem(changeTo(token, f, a, f.player(0), 10_000L, CAPTAIN), 403, "NOT_AUCTION_OWNER");
        }
        assertAvailableNotRetained(f, f.player(1));
        assertPlayerCaptaincy(f, f.player(0), RETAINED);
        // the refused calls did not occupy the captain slot
        retainAs(f.token(), f, a, f.player(1), 10_000L, CAPTAIN).then().statusCode(201);
    }

    // ---------------------------------------------------------------- not found

    @Test
    @Tag("EDGE")
    void unknownTeamPlayerOrAuctionIsNotFoundForCaptaincyCalls() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        Fixture other = fixture(2, 5, 3, 1, 1);
        assertProblem(retainAs(f.token(), f, other.team(0), f.player(0), 10_000L, CAPTAIN), 404, "TEAM_NOT_FOUND");
        assertProblem(retainAs(f.token(), f, 999_999_999L, f.player(0), 10_000L, CAPTAIN), 404, "TEAM_NOT_FOUND");
        assertProblem(retainAs(f.token(), f, f.team(0), other.player(0), 10_000L, CAPTAIN), 404, "PLAYER_NOT_FOUND");
        assertProblem(retainAs(f.token(), f, f.team(0), 999_999_999L, 10_000L, VICE), 404, "PLAYER_NOT_FOUND");
        assertProblem(
                retainAs(f.token(), unknownAuctionId(), f.team(0), f.player(0), 10_000L, CAPTAIN),
                404,
                "AUCTION_NOT_FOUND");
        assertAvailableNotRetained(f, f.player(0));
        assertAvailableNotRetained(other, other.player(0));
        // nothing took the captain slot
        retainAs(f.token(), f, f.team(0), f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
    }

    // ---------------------------------------------------------------- concurrency and idempotency

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void twoRetentionsAsCaptainForTheSameTeamLetExactlyOneIn() throws Exception {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        List<Response> responses = together(
                () -> retainAs(f.token(), f, a, f.player(0), 1_000L, CAPTAIN),
                () -> retainAs(f.token(), f, a, f.player(1), 1_000L, CAPTAIN));
        assertThat(responses.stream().map(Response::statusCode).sorted().toList()).containsExactly(201, 409);
        Response loser = responses.get(0).statusCode() == 409 ? responses.get(0) : responses.get(1);
        assertProblem(loser, 409, "CAPTAINCY_TAKEN");
        assertThat(squadCaptaincy(f, a).values()).containsExactly(CAPTAIN);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void twoRetentionsAsViceCaptainForTheSameTeamLetExactlyOneIn() throws Exception {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        List<Response> responses = together(
                () -> retainAs(f.token(), f, a, f.player(0), 1_000L, VICE),
                () -> retainAs(f.token(), f, a, f.player(1), 1_000L, VICE));
        assertThat(responses.stream().map(Response::statusCode).sorted().toList()).containsExactly(201, 409);
        Response loser = responses.get(0).statusCode() == 409 ? responses.get(0) : responses.get(1);
        assertProblem(loser, 409, "CAPTAINCY_TAKEN");
        assertThat(squadCaptaincy(f, a).values()).containsExactly(VICE);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void twoChangesToCaptainForTheSameTeamLetExactlyOneIn() throws Exception {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 1_000L, null).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 1_000L, null).then().statusCode(201);
        List<Response> responses = together(
                () -> changeTo(f.token(), f, a, f.player(0), 1_000L, CAPTAIN),
                () -> changeTo(f.token(), f, a, f.player(1), 1_000L, CAPTAIN));
        assertThat(responses.stream().map(Response::statusCode).sorted().toList()).containsExactly(200, 409);
        Response loser = responses.get(0).statusCode() == 409 ? responses.get(0) : responses.get(1);
        assertProblem(loser, 409, "CAPTAINCY_TAKEN");
        assertThat(squadCaptaincy(f, a).values()).containsExactlyInAnyOrder(CAPTAIN, RETAINED);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void twoTeamsCanTakeTheirCaptainAtTheSameTime() throws Exception {
        Fixture f = fixture(2, 5, 3, 2, 2);
        List<Response> responses = together(
                () -> retainAs(f.token(), f, f.team(0), f.player(0), 1_000L, CAPTAIN),
                () -> retainAs(f.token(), f, f.team(1), f.player(1), 1_000L, CAPTAIN));
        assertThat(responses.stream().map(Response::statusCode).toList()).containsExactly(201, 201);
        assertPlayerCaptaincy(f, f.player(0), CAPTAIN);
        assertPlayerCaptaincy(f, f.player(1), CAPTAIN);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void repeatingTheSameCaptainRetentionIsRefusedAndKeepsTheFirst() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        long p = f.player(0);
        retainAs(f.token(), f, a, p, 20_000L, CAPTAIN).then().statusCode(201);

        Response again = retainAs(f.token(), f, a, p, 20_000L, CAPTAIN);
        assertThat(again.statusCode()).as(again.asString()).isEqualTo(409);
        assertThat(again.contentType()).startsWith("application/problem+json");

        assertRetainedWith(player(f, p), p, a, 20_000L, CAPTAIN);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(p, CAPTAIN));
        // the repeat took nothing from the purse
        retainAs(f.token(), f, a, f.player(1), 80_000L, null).then().statusCode(201);
    }
}
