package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotsPath;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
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
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-027 follow-up (sign-off round): the answers given after the first test round, Q48 (a price change follows the
 * retain rules, AC-11), Q49 (change or release on a team that does not hold the player as retained, AC-12), Q50
 * (clearing the limit while players are retained, AC-13) and the chosen-lot check of AC-10 / FEAT-024 AC-3. New class
 * so that the existing FEAT-027 classes stay untouched.
 */
@Tag("FEAT-027")
class FEAT027FollowUpFT extends FunctionalTestBase {

    /** DRAFT, budget 100,000, minBid 1,000, min squad 3, max 5, limit 3; the given teams (owners not accepted) and players. */
    private static Fixture draft(int teams, int players) {
        return fixture(3, 5, 3, teams, players);
    }

    /** Two accepted teams, m = 1, M = 2, limit 2, budget 100,000 (as in the existing lock tests). */
    private static Fixture startable(int players) {
        return fixture(100_000L, 1_000L, 1, 2, 2, 2, players, true);
    }

    private static long soldPrice(Fixture f, long playerId) {
        return ((Number) player(f, playerId).get("soldPrice")).longValue();
    }

    private static void assertStillRetained(Fixture f, long playerId, long teamId, long price) {
        assertRetainedPlayer(player(f, playerId), playerId, teamId, price);
    }

    // ---------------------------------------------------------------- AC-11 / Q48: price change follows the retain rules

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void changingThePriceBelowTheMinimumBidIsRejectedAndNothingChanges() {
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        for (long price : new long[] {500L, 999L, 1L, 0L, -1_000L}) {
            assertValidationFailed(changePrice(f.token(), f.id(), a, p, price));
        }
        assertStillRetained(f, p, a, 20_000L);
        // the spend is still 20,000: 90,000 does not fit the 80,000 left, 80,000 does
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 90_000L), 409, "PURSE_CHECK_FAILED");
        retain(f.token(), f.id(), a, f.player(1), 80_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void changingThePriceToAValueThatIsNotRoundIsRejectedAndNothingChanges() {
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        for (long price : new long[] {20_001L, 25_000L, 12_345L, 1_001L}) {
            assertValidationFailed(changePrice(f.token(), f.id(), a, p, price));
        }
        assertStillRetained(f, p, a, 20_000L);
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 90_000L), 409, "PURSE_CHECK_FAILED");
        retain(f.token(), f.id(), a, f.player(1), 80_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void changingThePriceWithAMissingOrNullPriceIsRejected() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        assertValidationFailed(changePrice(f.token(), f.id(), a, p, null));
        assertValidationFailed(authed(f.token())
                .contentType(ContentType.JSON)
                .body(Map.of())
                .put(RetentionTestHelper.retainedPlayerPath(f.id(), a, p)));
        assertStillRetained(f, p, a, 20_000L);
    }

    /** Purse available for the change = remaining purse + the player's current price (Q48). */
    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void changingThePriceAboveTheRemainingPurseButWithinRemainingPlusCurrentPriceIsAccepted() {
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);
        retain(f.token(), f.id(), a, f.player(1), 50_000L).then().statusCode(201); // 30,000 left

        // 40,000 is above the 30,000 left but within 30,000 + 20,000
        assertRetainedPlayer(changePrice(f.token(), f.id(), a, f.player(0), 40_000L), 200, f.player(0), a, 40_000L);
        // spent is now 90,000, 10,000 left: another 20,000 does not fit, 10,000 does
        assertProblem(retain(f.token(), f.id(), a, f.player(2), 20_000L), 409, "PURSE_CHECK_FAILED");
        retain(f.token(), f.id(), a, f.player(2), 10_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void changingThePriceAboveTheRemainingPursePlusCurrentPriceIsRefusedAndTheExactLimitIsAccepted() {
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);
        retain(f.token(), f.id(), a, f.player(1), 50_000L).then().statusCode(201); // 30,000 left, 50,000 for p

        assertProblem(changePrice(f.token(), f.id(), a, p, 60_000L), 409, "PURSE_CHECK_FAILED");
        assertProblem(changePrice(f.token(), f.id(), a, p, 200_000L), 409, "PURSE_CHECK_FAILED");
        assertStillRetained(f, p, a, 20_000L);
        assertStillRetained(f, f.player(1), a, 50_000L);
        // spend unchanged: 30,000 left, so a third retention at 30,000 would fit; 40,000 does not
        assertProblem(retain(f.token(), f.id(), a, f.player(2), 40_000L), 409, "PURSE_CHECK_FAILED");

        // exactly remaining + current price is accepted and uses up the purse
        assertRetainedPlayer(changePrice(f.token(), f.id(), a, p, 50_000L), 200, p, a, 50_000L);
        assertProblem(retain(f.token(), f.id(), a, f.player(2), 1_000L), 409, "PURSE_CHECK_FAILED");
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    @Tag("BR-4")
    void changingThePriceThatLeavesTooLittleForTheMinimumSquadIsRefusedAndNothingChanges() {
        Fixture f = draft(1, 3); // min squad 3: after P two more players at 1,000 each must be affordable
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        // 100,000 equals remaining + current price, but leaves nothing for the two other squad places
        assertProblem(changePrice(f.token(), f.id(), a, p, 100_000L), 409, "PURSE_CHECK_FAILED");
        assertStillRetained(f, p, a, 20_000L);
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 90_000L), 409, "PURSE_CHECK_FAILED");
        // 80,000 would leave nothing for the third squad place (min squad check, AC-6)
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 80_000L), 409, "PURSE_CHECK_FAILED");
        assertAvailableNotRetained(f, f.player(1));

        // 90,000 leaves 10,000 for two places: accepted
        assertRetainedPlayer(changePrice(f.token(), f.id(), a, p, 90_000L), 200, p, a, 90_000L);
        assertThat(soldPrice(f, p)).isEqualTo(90_000L);
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void aPriceChangeToTheMinimumBidIsAccepted() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        assertRetainedPlayer(changePrice(f.token(), f.id(), a, p, 1_000L), 200, p, a, 1_000L);
        assertThat(soldPrice(f, p)).isEqualTo(1_000L);
    }

    // ---------------------------------------------------------------- AC-12 / Q49: change or release on a team that does not hold the player

    @Test
    @Tag("AC-12")
    @Tag("BR-7")
    void changeOrReleaseOnAnotherTeamsRetainedPlayerIsPlayerNotFoundAndNothingChanges() {
        Fixture f = fixture(2, 5, 3, 2, 3);
        long a = f.team(0);
        long b = f.team(1);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        assertProblem(changePrice(f.token(), f.id(), b, p, 30_000L), 404, "PLAYER_NOT_FOUND");
        assertProblem(release(f.token(), f.id(), b, p), 404, "PLAYER_NOT_FOUND");
        assertStillRetained(f, p, a, 20_000L);
        // B was not charged or refunded: its full purse is still there
        retain(f.token(), f.id(), b, f.player(1), 80_000L).then().statusCode(201);
        // A is untouched: 80,000 left, so 90,000 is refused and 80,000 is accepted
        assertProblem(retain(f.token(), f.id(), a, f.player(2), 90_000L), 409, "PURSE_CHECK_FAILED");
        retain(f.token(), f.id(), a, f.player(2), 80_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-12")
    @Tag("BR-7")
    void changeOrReleaseOnAnAvailablePlayerIsPlayerNotFoundAndNothingChanges() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        long available = f.player(1);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);

        assertProblem(changePrice(f.token(), f.id(), a, available, 30_000L), 404, "PLAYER_NOT_FOUND");
        assertProblem(release(f.token(), f.id(), a, available), 404, "PLAYER_NOT_FOUND");
        assertAvailableNotRetained(f, available);
        assertStillRetained(f, f.player(0), a, 20_000L);
    }

    @Test
    @Tag("AC-12")
    @Tag("BR-7")
    void changeOrReleaseOfAReleasedPlayerIsPlayerNotFound() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);
        release(f.token(), f.id(), a, p).then().statusCode(204);

        assertProblem(release(f.token(), f.id(), a, p), 404, "PLAYER_NOT_FOUND");
        assertProblem(changePrice(f.token(), f.id(), a, p, 30_000L), 404, "PLAYER_NOT_FOUND");
        assertAvailableNotRetained(f, p);
    }

    /** Q49: once LIVE or COMPLETED, AUCTION_LOCKED answers before PLAYER_NOT_FOUND, also for a player sold by bidding. */
    @Test
    @Tag("AC-12")
    @Tag("AC-8")
    @Tag("BR-7")
    void liveAndCompletedAuctionsAnswerAuctionLockedBeforePlayerNotFound() {
        Fixture f = startable(4);
        long a = f.team(0);
        long b = f.team(1);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);
        start(f.token(), f.id()).then().statusCode(200);

        // a player sold by bidding (to team B)
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long bidSold = lotPlayerIdOf(open);
        bid(f.owner(1).accessToken(), f.id(), lotIdOf(open), 0, 1_000L).then().statusCode(200);
        sold(f.token(), f.id(), lotIdOf(open), 1).then().statusCode(200);

        assertLockedForNonRetained(f, a, b, bidSold);
        complete(f.token(), f.id()).then().statusCode(200);
        assertLockedForNonRetained(f, a, b, bidSold);
        assertStillRetained(f, f.player(0), a, 20_000L);
    }

    private static void assertLockedForNonRetained(Fixture f, long a, long b, long bidSold) {
        long retainedByA = f.player(0);
        // another team's retained player, an unknown-to-the-team player, a player sold by bidding
        assertProblem(changePrice(f.token(), f.id(), b, retainedByA, 30_000L), 409, "AUCTION_LOCKED");
        assertProblem(release(f.token(), f.id(), b, retainedByA), 409, "AUCTION_LOCKED");
        assertProblem(changePrice(f.token(), f.id(), a, bidSold, 30_000L), 409, "AUCTION_LOCKED");
        assertProblem(release(f.token(), f.id(), a, bidSold), 409, "AUCTION_LOCKED");
        assertProblem(changePrice(f.token(), f.id(), b, bidSold, 30_000L), 409, "AUCTION_LOCKED");
        assertProblem(release(f.token(), f.id(), b, bidSold), 409, "AUCTION_LOCKED");
        assertThat(player(f, bidSold).get("retained")).isEqualTo(false);
        assertThat(player(f, bidSold).get("status")).isEqualTo("SOLD");
    }

    // ---------------------------------------------------------------- AC-13 / Q50: clearing the limit while players are retained

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void clearingTheLimitWhileATeamHasRetainedPlayersIsRefusedAndNothingChanges() {
        Fixture f = fixture(2, 5, 3, 2, 2);
        long b = f.team(1); // any team counts, not only the first
        retain(f.token(), f.id(), b, f.player(0), 20_000L).then().statusCode(201);

        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("maxRetainedPerTeam", null);
        overrides.put("name", "Renamed Cup");
        String nameBefore = getAuction(f.token(), f.id()).path("name");
        Response refused = editAuction(f, overrides);
        assertProblem(refused, 409, "VALIDATION_FAILED");

        Response after = getAuction(f.token(), f.id());
        assertThat(((Number) after.path("maxRetainedPerTeam")).intValue()).isEqualTo(3);
        assertThat((String) after.path("name")).isEqualTo(nameBefore);
        assertStillRetained(f, f.player(0), b, 20_000L);
        // retention still on: another retention is accepted
        retain(f.token(), f.id(), b, f.player(1), 10_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-13")
    @Tag("BR-9")
    void clearingTheLimitWorksOnceEveryRetainedPlayerIsReleased() {
        Fixture f = fixture(2, 5, 3, 2, 2);
        retain(f.token(), f.id(), f.team(0), f.player(0), 20_000L).then().statusCode(201);
        retain(f.token(), f.id(), f.team(1), f.player(1), 20_000L).then().statusCode(201);

        assertProblem(setMaxRetained(f, null), 409, "VALIDATION_FAILED");
        release(f.token(), f.id(), f.team(0), f.player(0)).then().statusCode(204);
        assertProblem(setMaxRetained(f, null), 409, "VALIDATION_FAILED"); // team 2 still holds one
        release(f.token(), f.id(), f.team(1), f.player(1)).then().statusCode(204);

        Response cleared = setMaxRetained(f, null);
        cleared.then().statusCode(200);
        assertThat((Object) cleared.path("maxRetainedPerTeam")).isNull();
        assertThat((Object) getAuction(f.token(), f.id()).path("maxRetainedPerTeam")).isNull();
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 409, "RETENTION_NOT_ENABLED");
    }

    // ---------------------------------------------------------------- AC-10 / FEAT-024 AC-3: a chosen lot refuses a retained player

    @Test
    @Tag("AC-10")
    @Tag("FEAT-024")
    @Tag("BR-8")
    void puttingUpARetainedPlayerByIdIsRefusedAndNothingChanges() {
        Fixture f = startable(4);
        long a = f.team(0);
        long retained = f.player(0);
        retain(f.token(), f.id(), a, retained, 20_000L).then().statusCode(201);
        start(f.token(), f.id()).then().statusCode(200);
        long seqBefore = seqOf(stateMap(getLiveState(f.token(), f.id())));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playerId", retained);
        Response refused = authed(f.token()).contentType(ContentType.JSON).body(body).post(lotsPath(f.id()));
        Map<String, Object> state = assertConflictWithState(refused, "PLAYER_NOT_AVAILABLE");
        assertThat(state.get("lot")).isNull();

        Map<String, Object> live = stateMap(getLiveState(f.token(), f.id()));
        assertThat(live.get("lot")).isNull();
        assertThat(seqOf(live)).isEqualTo(seqBefore);
        assertStillRetained(f, retained, a, 20_000L);
        assertPurse(f, a, 20_000L, 80_000L, 1);

        // a normal lot can still be put up and is never the retained player
        Map<String, Object> next = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        assertThat(lotPlayerIdOf(next)).isNotEqualTo(retained);
    }
}
