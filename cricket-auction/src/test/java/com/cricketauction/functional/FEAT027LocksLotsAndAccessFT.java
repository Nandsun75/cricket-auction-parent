package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.RetentionTestHelper.VALIDATION_STATUS;
import static com.cricketauction.functional.RetentionTestHelper.assertAvailableNotRetained;
import static com.cricketauction.functional.RetentionTestHelper.assertPurse;
import static com.cricketauction.functional.RetentionTestHelper.assertRetainedPlayer;
import static com.cricketauction.functional.RetentionTestHelper.assertValidationFailed;
import static com.cricketauction.functional.RetentionTestHelper.changePrice;
import static com.cricketauction.functional.RetentionTestHelper.editAuction;
import static com.cricketauction.functional.RetentionTestHelper.fixture;
import static com.cricketauction.functional.RetentionTestHelper.player;
import static com.cricketauction.functional.RetentionTestHelper.release;
import static com.cricketauction.functional.RetentionTestHelper.retain;
import static com.cricketauction.functional.RetentionTestHelper.setMaxRetained;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-027 (Retained players) black-box functional tests for the locks and the auction flow: AC-8 (LIVE / COMPLETED
 * lock), AC-9 and BR-9 (deletes and auction edits guarded by retentions), BR-8 and AC-10 (start check, lots, results
 * and card), plus auth, not-found and concurrency edges.
 */
@Tag("FEAT-027")
class FEAT027LocksLotsAndAccessFT extends FunctionalTestBase {

    /** Two accepted teams, m = 1, M = 2, limit 2, budget 100,000; the given number of players. */
    private static Fixture startable(int players) {
        return RetentionTestHelper.fixture(100_000L, 1_000L, 1, 2, 2, 2, players, true);
    }

    /** A LIVE auction where team A retained player 0 at 20,000 in DRAFT (R = 3 - 1 = 2, 3 available). */
    private static Fixture liveWithRetention() {
        Fixture f = startable(4);
        retain(f.token(), f.id(), f.team(0), f.player(0), 20_000L).then().statusCode(201);
        start(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    private static void assertLockedAndUnchanged(Fixture f) {
        assertProblem(retain(f.token(), f.id(), f.team(1), f.player(1), 1_000L), 409, "AUCTION_LOCKED");
        assertProblem(changePrice(f.token(), f.id(), f.team(0), f.player(0), 30_000L), 409, "AUCTION_LOCKED");
        assertProblem(release(f.token(), f.id(), f.team(0), f.player(0)), 409, "AUCTION_LOCKED");

        assertRetainedPlayer(player(f, f.player(0)), f.player(0), f.team(0), 20_000L);
        assertPurse(f, f.team(0), 20_000L, 80_000L, 1);
        assertPurse(f, f.team(1), 0L, 100_000L, 0);
    }

    // ---------------------------------------------------------------- AC-8

    @Test
    @Tag("AC-8")
    void liveAuctionRefusesRetainChangeAndRelease() {
        Fixture f = liveWithRetention();
        assertLockedAndUnchanged(f);
        assertThat(player(f, f.player(1)).get("status")).isEqualTo("AVAILABLE");
    }

    @Test
    @Tag("AC-8")
    void completedAuctionRefusesRetainChangeAndRelease() {
        Fixture f = liveWithRetention();
        complete(f.token(), f.id()).then().statusCode(200);
        assertLockedAndUnchanged(f);
    }

    // ---------------------------------------------------------------- AC-9 / BR-9

    @Test
    @Tag("AC-9")
    @Tag("BR-9")
    void retainedPlayerCannotBeDeletedUntilReleased() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        long p = f.player(0);
        retain(f.token(), f.id(), f.team(0), p, 20_000L).then().statusCode(201);

        assertProblem(deletePlayer(f.token(), f.id(), p), 409, "PLAYER_RETAINED");
        assertRetainedPlayer(player(f, p), p, f.team(0), 20_000L);

        release(f.token(), f.id(), f.team(0), p).then().statusCode(204);
        deletePlayer(f.token(), f.id(), p).then().statusCode(204);
    }

    @Test
    @Tag("AC-9")
    @Tag("BR-9")
    void teamWithRetainedPlayersCannotBeRemovedUntilReleased() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);
        retain(f.token(), f.id(), a, f.player(1), 10_000L).then().statusCode(201);

        assertProblem(deleteTeam(f.token(), f.id(), a), 409, "TEAM_HAS_RETAINED_PLAYERS");
        getTeam(f.token(), f.id(), a).then().statusCode(200);

        release(f.token(), f.id(), a, f.player(0)).then().statusCode(204);
        assertProblem(deleteTeam(f.token(), f.id(), a), 409, "TEAM_HAS_RETAINED_PLAYERS");

        release(f.token(), f.id(), a, f.player(1)).then().statusCode(204);
        deleteTeam(f.token(), f.id(), a).then().statusCode(204);
        assertAvailableNotRetained(f, f.player(0));
        assertAvailableNotRetained(f, f.player(1));
    }

    @Test
    @Tag("AC-9")
    @Tag("BR-9")
    void maxRetainedCannotGoBelowATeamsRetainedCount() {
        Fixture f = fixture(2, 5, 3, 2, 4);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
        retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L).then().statusCode(201);
        retain(f.token(), f.id(), f.team(1), f.player(2), 1_000L).then().statusCode(201);

        // AC-9 gives 409 (VALIDATION_FAILED) for this case
        assertProblem(setMaxRetained(f, 1), 409, "VALIDATION_FAILED");
        assertThat(((Number) getAuction(f.token(), f.id()).path("maxRetainedPerTeam")).intValue()).isEqualTo(3);

        // equal to the largest count is fine
        Response lowered = setMaxRetained(f, 2);
        lowered.then().statusCode(200);
        assertThat(((Number) lowered.path("maxRetainedPerTeam")).intValue()).isEqualTo(2);
        // the new limit applies: A is at 2
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(3), 1_000L), 409, "RETENTION_LIMIT_REACHED");
    }

    /** BR-9 names no error code for these two edits: assert only that they are refused and change nothing. */
    private static void assertEditRefused(Response response) {
        assertThat(response.statusCode()).as("status of %s", response.asString()).isIn(409, VALIDATION_STATUS);
        assertThat(response.contentType()).startsWith("application/problem+json");
    }

    @Test
    @Tag("BR-9")
    void budgetCannotGoBelowATeamsSpend() {
        // m = 1 so a budget of 15,000 or 20,000 is otherwise valid (minBid 1,000)
        Fixture f = fixture(1, 5, 3, 1, 1);
        retain(f.token(), f.id(), f.team(0), f.player(0), 20_000L).then().statusCode(201);

        assertEditRefused(editAuction(f, Map.of("budgetPerTeam", 15_000L)));
        assertThat(((Number) getAuction(f.token(), f.id()).path("budgetPerTeam")).longValue()).isEqualTo(100_000L);

        editAuction(f, Map.of("budgetPerTeam", 20_000L)).then().statusCode(200);
        assertThat(((Number) getAuction(f.token(), f.id()).path("budgetPerTeam")).longValue()).isEqualTo(20_000L);
    }

    @Test
    @Tag("BR-9")
    void maxPlayersCannotGoBelowATeamsRetainedCount() {
        Fixture f = fixture(1, 5, 3, 1, 3);
        for (int i = 0; i < 3; i++) {
            retain(f.token(), f.id(), f.team(0), f.player(i), 1_000L).then().statusCode(201);
        }
        assertEditRefused(editAuction(f, Map.of("maxPlayersPerTeam", 2, "maxRetainedPerTeam", 2)));
        assertThat(((Number) getAuction(f.token(), f.id()).path("maxPlayersPerTeam")).intValue()).isEqualTo(5);

        editAuction(f, Map.of("maxPlayersPerTeam", 3, "maxRetainedPerTeam", 3)).then().statusCode(200);
        assertThat(((Number) getAuction(f.token(), f.id()).path("maxPlayersPerTeam")).intValue()).isEqualTo(3);
    }

    // ---------------------------------------------------------------- BR-8: start check

    @Test
    @Tag("BR-8")
    void startCountsThePlayersStillNeededAfterRetentions() {
        // m = M = 2, two accepted teams: R = 4 without retentions; one retained -> 3 needed
        Fixture f = RetentionTestHelper.fixture(100_000L, 1_000L, 2, 2, 2, 2, 3, true);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);

        // 2 players still available < 3 needed
        assertProblem(start(f.token(), f.id()), 409, "START_PRECONDITIONS_NOT_MET");

        // 3 available = 3 needed (4 players in all would be needed without the retention)
        addPlayers(f.token(), f.id(), 1);
        start(f.token(), f.id()).then().statusCode(200);
    }

    // ---------------------------------------------------------------- AC-10 / BR-8 / BR-10

    @Test
    @Tag("AC-10")
    @Tag("BR-8")
    @Tag("BR-10")
    @SuppressWarnings("unchecked")
    void retainedPlayersAreNeverPutUpAndShowInResultsButNotInTheMvp() {
        Fixture f = startable(6);
        long a = f.team(0);
        long b = f.team(1);
        retain(f.token(), f.id(), a, f.player(0), 50_000L).then().statusCode(201);
        retain(f.token(), f.id(), b, f.player(1), 30_000L).then().statusCode(201);
        Set<Long> retained = Set.of(f.player(0), f.player(1));
        start(f.token(), f.id()).then().statusCode(200);

        // first lot is sold live to B at 1,000; the others go unsold; every put up is a non-retained player
        Set<Long> putUpIds = new HashSet<>();
        Map<String, Object> first = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long liveSold = lotPlayerIdOf(first);
        putUpIds.add(liveSold);
        bid(f.owner(1).accessToken(), f.id(), lotIdOf(first), 0, 1_000L).then().statusCode(200);
        sold(f.token(), f.id(), lotIdOf(first), 1).then().statusCode(200);
        for (int i = 0; i < 3; i++) {
            Map<String, Object> opened =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            putUpIds.add(lotPlayerIdOf(opened));
            long lotVersion = ((Number) ((Map<String, Object>) opened.get("lot")).get("version")).longValue();
            unsold(f.token(), f.id(), lotIdOf(opened), lotVersion).then().statusCode(200);
        }
        assertProblem(putUp(f.token(), f.id()), 409, "NO_PLAYER_AVAILABLE");
        assertThat(putUpIds).hasSize(4).doesNotContainAnyElementsOf(retained);

        complete(f.token(), f.id()).then().statusCode(200);

        // all players: the retained ones are SOLD, retained, with their price and team
        List<Map<String, Object>> items = authed(null)
                .get(AuctionTestHelper.AUCTIONS + "/" + f.id() + "/results/players")
                .then()
                .statusCode(200)
                .extract()
                .path("items");
        assertThat(items).hasSize(6);
        for (Map<String, Object> item : items) {
            long id = ((Number) item.get("playerId")).longValue();
            if (id == f.player(0) || id == f.player(1)) {
                assertThat(item.get("retained")).as("retained of %d", id).isEqualTo(true);
                assertThat(item.get("result")).isEqualTo("SOLD");
                assertThat(item.get("captaincy")).isEqualTo("RETAINED");
                long team = ((Number) ((Map<String, Object>) item.get("soldTeam")).get("id")).longValue();
                assertThat(team).isEqualTo(id == f.player(0) ? a : b);
                assertThat(((Number) item.get("soldPrice")).longValue()).isEqualTo(id == f.player(0) ? 50_000L : 30_000L);
            } else {
                // the card omits the key when false (DEF-11 undecided): only require that it is not true
                assertThat(item.get("retained")).as("retained of %d", id).isNotEqualTo(true);
            }
        }

        // MVP: only the live sale, although the retained prices are higher
        List<Map<String, Object>> mvp = authed(null)
                .get(AuctionTestHelper.AUCTIONS + "/" + f.id() + "/results/mvp")
                .then()
                .statusCode(200)
                .extract()
                .path("items");
        List<Long> mvpIds = new ArrayList<>();
        mvp.forEach(m -> mvpIds.add(((Number) m.get("playerId")).longValue()));
        assertThat(mvpIds).containsExactly(liveSold);

        // the player card of a retained player
        Map<String, Object> card = getCard(null, f.id(), f.player(0)).then().statusCode(200).extract().path("$");
        assertThat(card.get("retained")).isEqualTo(true);
        assertThat(card.get("result")).isEqualTo("SOLD");
        assertThat(((Number) card.get("soldPrice")).longValue()).isEqualTo(50_000L);
        assertThat(((Number) ((Map<String, Object>) card.get("soldTeam")).get("id")).longValue()).isEqualTo(a);

        // squads after completion still show the retained player
        List<Map<String, Object>> squadA = listPlayersBySoldTeamId(null, f.id(), a).path("$");
        assertThat(squadA).hasSize(1);
        assertRetainedPlayer(squadA.get(0), f.player(0), a, 50_000L);
    }

    // ---------------------------------------------------------------- auth

    @Test
    @Tag("EDGE")
    void callsWithoutATokenAreUnauthenticated() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        retain(f.token(), f.id(), f.team(0), f.player(0), 20_000L).then().statusCode(201);

        assertProblem(retain(null, f.id(), f.team(0), f.player(1), 1_000L), 401, "UNAUTHENTICATED");
        assertProblem(changePrice(null, f.id(), f.team(0), f.player(0), 30_000L), 401, "UNAUTHENTICATED");
        assertProblem(release(null, f.id(), f.team(0), f.player(0)), 401, "UNAUTHENTICATED");

        assertRetainedPlayer(player(f, f.player(0)), f.player(0), f.team(0), 20_000L);
        assertAvailableNotRetained(f, f.player(1));
    }

    @Test
    @Tag("EDGE")
    void onlyTheAuctionOwnerMayRetainChangeOrRelease() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        retain(f.token(), f.id(), f.team(0), f.player(0), 20_000L).then().statusCode(201);
        TestUser otherAuctioneer = freshAuctioneer();

        for (String token : new String[] {otherAuctioneer.accessToken(), f.owner(0).accessToken()}) {
            assertProblem(retain(token, f.id(), f.team(0), f.player(1), 1_000L), 403, "NOT_AUCTION_OWNER");
            assertProblem(changePrice(token, f.id(), f.team(0), f.player(0), 30_000L), 403, "NOT_AUCTION_OWNER");
            assertProblem(release(token, f.id(), f.team(0), f.player(0)), 403, "NOT_AUCTION_OWNER");
        }
        assertRetainedPlayer(player(f, f.player(0)), f.player(0), f.team(0), 20_000L);
        assertAvailableNotRetained(f, f.player(1));
    }

    // ---------------------------------------------------------------- not found

    @Test
    @Tag("EDGE")
    void unknownOrForeignTeamIsNotFound() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        Fixture other = fixture(2, 5, 3, 1, 1);
        for (long team : new long[] {other.team(0), 999_999_999L}) {
            assertProblem(retain(f.token(), f.id(), team, f.player(0), 1_000L), 404, "TEAM_NOT_FOUND");
        }
        assertAvailableNotRetained(f, f.player(0));
    }

    @Test
    @Tag("EDGE")
    void unknownOrForeignPlayerIsNotFound() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        Fixture other = fixture(2, 5, 3, 1, 1);
        for (long p : new long[] {other.player(0), 999_999_999L}) {
            assertProblem(retain(f.token(), f.id(), f.team(0), p, 1_000L), 404, "PLAYER_NOT_FOUND");
        }
        assertAvailableNotRetained(other, other.player(0));
    }

    @Test
    @Tag("EDGE")
    void unknownAuctionIsNotFound() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        assertProblem(retain(f.token(), unknownAuctionId(), f.team(0), f.player(0), 1_000L), 404, "AUCTION_NOT_FOUND");
    }

    // ---------------------------------------------------------------- concurrency

    @Test
    @Tag("EDGE")
    @Tag("BR-6")
    void samePlayerRetainedByTwoTeamsAtOnceGoesToExactlyOne() throws Exception {
        Fixture f = fixture(2, 5, 3, 2, 1);
        long p = f.player(0);
        List<Response> responses = together(
                () -> retain(f.token(), f.id(), f.team(0), p, 20_000L),
                () -> retain(f.token(), f.id(), f.team(1), p, 20_000L));
        List<Integer> statuses = responses.stream().map(Response::statusCode).sorted().toList();
        assertThat(statuses).containsExactly(201, 409);
        Response winner = responses.get(0).statusCode() == 201 ? responses.get(0) : responses.get(1);
        Response loser = responses.get(0).statusCode() == 201 ? responses.get(1) : responses.get(0);
        assertProblem(loser, 409, "PLAYER_NOT_AVAILABLE");
        long winningTeam = ((Number) winner.path("soldTeamId")).longValue();
        assertRetainedPlayer(player(f, p), p, winningTeam, 20_000L);
        long losingTeam = winningTeam == f.team(0) ? f.team(1) : f.team(0);
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), losingTeam).path("$")).isEmpty();
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-5")
    void twoRetentionsForTheLastSlotAtOnceLetExactlyOneIn() throws Exception {
        Fixture f = fixture(2, 5, 1, 1, 2);
        List<Response> responses = together(
                () -> retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L),
                () -> retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L));
        assertThat(responses.stream().map(Response::statusCode).sorted().toList()).containsExactly(201, 409);
        Response loser = responses.get(0).statusCode() == 409 ? responses.get(0) : responses.get(1);
        assertProblem(loser, 409, "RETENTION_LIMIT_REACHED");
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), f.team(0)).path("$")).hasSize(1);
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void twoRetentionsThatTogetherExceedThePurseLetExactlyOneIn() throws Exception {
        // m = 1: the cap is the remaining purse; 60,000 + 60,000 > 100,000
        Fixture f = fixture(1, 5, 3, 1, 2);
        List<Response> responses = together(
                () -> retain(f.token(), f.id(), f.team(0), f.player(0), 60_000L),
                () -> retain(f.token(), f.id(), f.team(0), f.player(1), 60_000L));
        assertThat(responses.stream().map(Response::statusCode).sorted().toList()).containsExactly(201, 409);
        Response loser = responses.get(0).statusCode() == 409 ? responses.get(0) : responses.get(1);
        assertProblem(loser, 409, "PURSE_CHECK_FAILED");
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), f.team(0)).path("$")).hasSize(1);
    }
}
