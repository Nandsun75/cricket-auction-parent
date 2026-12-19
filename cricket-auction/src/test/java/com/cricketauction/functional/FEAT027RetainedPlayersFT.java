package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.RetentionTestHelper.assertAvailableNotRetained;
import static com.cricketauction.functional.RetentionTestHelper.assertPurse;
import static com.cricketauction.functional.RetentionTestHelper.assertRetainedPlayer;
import static com.cricketauction.functional.RetentionTestHelper.assertValidationFailed;
import static com.cricketauction.functional.RetentionTestHelper.changePrice;
import static com.cricketauction.functional.RetentionTestHelper.fixture;
import static com.cricketauction.functional.RetentionTestHelper.player;
import static com.cricketauction.functional.RetentionTestHelper.release;
import static com.cricketauction.functional.RetentionTestHelper.retain;
import static com.cricketauction.functional.RetentionTestHelper.retainBody;
import static com.cricketauction.functional.RetentionTestHelper.retainRaw;
import static com.cricketauction.functional.RetentionTestHelper.retentionAuctionBody;
import static com.cricketauction.functional.RetentionTestHelper.setMaxRetained;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-027 (Retained players) black-box functional tests for the auction setting and the retain / change / release
 * calls in DRAFT: AC-1..AC-7 with BR-1, BR-3, BR-4, BR-5, BR-6 and BR-7. In DRAFT the team purse is not shown
 * (FEAT-006), so the spend is checked through the purse rules (a price that only fits if the spend was taken or
 * refunded) and, after the auction is started, through the team's purse.
 */
@Tag("FEAT-027")
class FEAT027RetainedPlayersFT extends FunctionalTestBase {

    // ---------------------------------------------------------------- AC-1 / BR-1: the auction setting

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void auctionCreatedWithMaxRetainedShowsIt() {
        TestUser a = freshAuctioneer();
        Response created = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, 3));
        created.then().statusCode(201);
        assertThat(((Number) created.path("maxRetainedPerTeam")).intValue()).isEqualTo(3);
        String id = created.path("id");
        Response viewed = getAuction(a.accessToken(), id);
        viewed.then().statusCode(200);
        assertThat(((Number) viewed.path("maxRetainedPerTeam")).intValue()).isEqualTo(3);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void auctionCreatedWithoutMaxRetainedHasRetentionOff() {
        Fixture f = fixture(2, 5, null, 1, 1);
        assertThat((Object) getAuction(f.token(), f.id()).path("maxRetainedPerTeam")).isNull();
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 409, "RETENTION_NOT_ENABLED");
    }

    @Test
    @Tag("AC-1")
    @Tag("AC-2")
    @Tag("BR-1")
    void draftEditSetsThenClearsMaxRetained() {
        Fixture f = fixture(2, 5, null, 1, 2);

        Response set = setMaxRetained(f, 3);
        set.then().statusCode(200);
        assertThat(((Number) set.path("maxRetainedPerTeam")).intValue()).isEqualTo(3);
        assertThat(((Number) getAuction(f.token(), f.id()).path("maxRetainedPerTeam")).intValue()).isEqualTo(3);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
        release(f.token(), f.id(), f.team(0), f.player(0)).then().statusCode(204);

        Response cleared = setMaxRetained(f, null);
        cleared.then().statusCode(200);
        assertThat((Object) cleared.path("maxRetainedPerTeam")).isNull();
        assertThat((Object) getAuction(f.token(), f.id()).path("maxRetainedPerTeam")).isNull();
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L), 409, "RETENTION_NOT_ENABLED");
        assertAvailableNotRetained(f, f.player(1));
    }

    @Test
    @Tag("BR-1")
    void maxRetainedAcceptsOneAndThirtyAndUpToMaxPlayers() {
        TestUser a = freshAuctioneer();
        for (int value : new int[] {1, 30}) {
            Response created = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 30, value));
            created.then().statusCode(201);
            assertThat(((Number) created.path("maxRetainedPerTeam")).intValue()).isEqualTo(value);
        }
        // equal to max players per team
        Response equalToMax = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, 5));
        equalToMax.then().statusCode(201);
        assertThat(((Number) equalToMax.path("maxRetainedPerTeam")).intValue()).isEqualTo(5);
    }

    @Test
    @Tag("BR-1")
    void maxRetainedOutOfRangeIsRejectedOnCreate() {
        TestUser a = freshAuctioneer();
        // FEAT-034 BR-1: 0 is now valid (retention off); only below 0 and above 30 are rejected
        for (int value : new int[] {-1, 31}) {
            assertValidationFailed(postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 30, value)));
        }
        // more than max players per team
        assertValidationFailed(postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, 6)));
    }

    @Test
    @Tag("BR-1")
    void maxRetainedOutOfRangeIsRejectedOnEditAndKeepsTheValue() {
        Fixture f = fixture(2, 5, 2, 1, 1);
        // FEAT-034 BR-1: 0 is now valid (retention off); -1, 31 and above max players stay rejected
        for (int value : new int[] {-1, 31, 6}) {
            assertValidationFailed(setMaxRetained(f, value));
        }
        assertThat(((Number) getAuction(f.token(), f.id()).path("maxRetainedPerTeam")).intValue()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- AC-2

    @Test
    @Tag("AC-2")
    void retainWithRetentionOffIsRefusedAndChangesNothing() {
        Fixture f = fixture(2, 5, null, 2, 2);
        assertProblem(retain(f.token(), f.id(), f.team(1), f.player(1), 20_000L), 409, "RETENTION_NOT_ENABLED");
        assertAvailableNotRetained(f, f.player(1));
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), f.team(1)).path("$")).isEmpty();
    }

    // ---------------------------------------------------------------- AC-3 / BR-6

    @Test
    @Tag("AC-3")
    @Tag("BR-6")
    @Tag("BR-10")
    void retainMakesThePlayerSoldAndRetainedInTheTeamSquad() {
        Fixture f = fixture(2, 5, 3, 2, 3);
        long a = f.team(0);
        long p = f.player(0);

        assertRetainedPlayer(retain(f.token(), f.id(), a, p, 20_000L), 201, p, a, 20_000L);

        // single read and the squad agree
        assertRetainedPlayer(player(f, p), p, a, 20_000L);
        for (String token : new String[] {f.token(), null}) {
            List<Map<String, Object>> squad =
                    listPlayersBySoldTeamId(token, f.id(), a).then().statusCode(200).extract().path("$");
            assertThat(squad).hasSize(1);
            assertRetainedPlayer(squad.get(0), p, a, 20_000L);
        }
        // the other team's squad and the other players are untouched
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), f.team(1)).path("$")).isEmpty();
        assertAvailableNotRetained(f, f.player(1));
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-6")
    void retainedPriceIsTakenFromThePurseInDraft() {
        // min 2 players: after one retention the team needs one more player at minBid (1,000).
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);

        // spent 20,000 -> remaining 80,000; a second retention fills the minimum, so it may use all 80,000 but not more
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 90_000L), 409, "PURSE_CHECK_FAILED");
        assertAvailableNotRetained(f, f.player(1));
        assertRetainedPlayer(retain(f.token(), f.id(), a, f.player(1), 80_000L), 201, f.player(1), a, 80_000L);
        // remaining 0
        assertProblem(retain(f.token(), f.id(), a, f.player(2), 1_000L), 409, "PURSE_CHECK_FAILED");
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-6")
    @Tag("BR-8")
    void retainedPriceAndSquadShowInThePurseOnceLive() {
        // budget 100,000, m = 2, M = 3, two teams: R = (2 - 1) * 3 + 2 = 5, one retained -> 4 needed, 4 available
        Fixture f = RetentionTestHelper.fixture(100_000L, 1_000L, 2, 3, 3, 2, 5, true);
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);

        start(f.token(), f.id()).then().statusCode(200);

        assertPurse(f, a, 20_000L, 80_000L, 1);
        assertPurse(f, f.team(1), 0L, 100_000L, 0);
        assertRetainedPlayer(player(f, f.player(0)), f.player(0), a, 20_000L);
    }

    // ---------------------------------------------------------------- AC-4 / BR-5

    @Test
    @Tag("AC-4")
    @Tag("BR-5")
    void fourthRetentionOverALimitOfThreeIsRefused() {
        Fixture f = fixture(2, 5, 3, 2, 5);
        long a = f.team(0);
        for (int i = 0; i < 3; i++) {
            retain(f.token(), f.id(), a, f.player(i), 1_000L).then().statusCode(201);
        }
        assertProblem(retain(f.token(), f.id(), a, f.player(3), 1_000L), 409, "RETENTION_LIMIT_REACHED");
        assertAvailableNotRetained(f, f.player(3));
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), a).path("$")).hasSize(3);

        // the limit is per team: B can still retain
        retain(f.token(), f.id(), f.team(1), f.player(3), 1_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-5")
    void limitOfOneAllowsOneAndAfterAReleaseAnother() {
        Fixture f = fixture(2, 5, 1, 1, 2);
        long a = f.team(0);
        retain(f.token(), f.id(), a, f.player(0), 1_000L).then().statusCode(201);
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 1_000L), 409, "RETENTION_LIMIT_REACHED");

        release(f.token(), f.id(), a, f.player(0)).then().statusCode(204);
        retain(f.token(), f.id(), a, f.player(1), 1_000L).then().statusCode(201);
    }

    // ---------------------------------------------------------------- AC-5 / BR-3

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void priceBelowMinBidIsRejected() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        for (long price : new long[] {500L, 0L, -1_000L}) {
            assertValidationFailed(retain(f.token(), f.id(), f.team(0), f.player(0), price));
        }
        assertAvailableNotRetained(f, f.player(0));
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void priceThatIsNotRoundIsRejected() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        for (long price : new long[] {20_001L, 1_001L, 12_345L}) {
            assertValidationFailed(retain(f.token(), f.id(), f.team(0), f.player(0), price));
        }
        assertAvailableNotRetained(f, f.player(0));
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void priceEqualToMinBidIsAccepted() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        assertRetainedPlayer(
                retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 201, f.player(0), f.team(0), 1_000L);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void priceAboveTheRemainingPurseIsRefusedAndTheWholePurseIsAccepted() {
        // m = 1: one retention completes the minimum squad, so the cap is the remaining purse itself
        Fixture f = fixture(1, 3, 3, 2, 3);
        for (long price : new long[] {200_000L, 1_000_000_000L}) {
            assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), price), 409, "PURSE_CHECK_FAILED");
        }
        assertAvailableNotRetained(f, f.player(0));
        assertRetainedPlayer(
                retain(f.token(), f.id(), f.team(0), f.player(0), 100_000L), 201, f.player(0), f.team(0), 100_000L);
        // A has nothing left
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L), 409, "PURSE_CHECK_FAILED");
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void missingPriceOrPlayerIsRejected() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        Map<String, Object> noPrice = new LinkedHashMap<>();
        noPrice.put("playerId", String.valueOf(f.player(0)));
        assertValidationFailed(retainRaw(f.token(), f.id(), f.team(0), noPrice));
        assertValidationFailed(retainRaw(f.token(), f.id(), f.team(0), retainBody(String.valueOf(f.player(0)), null)));

        Map<String, Object> noPlayer = new LinkedHashMap<>();
        noPlayer.put("price", 1_000L);
        assertValidationFailed(retainRaw(f.token(), f.id(), f.team(0), noPlayer));
        assertAvailableNotRetained(f, f.player(0));
    }

    // ---------------------------------------------------------------- AC-6 / BR-4

    @Test
    @Tag("AC-6")
    @Tag("BR-4")
    void priceThatLeavesTooLittleForTheMinimumSquadIsRefused() {
        // budget 20,000, minBid 1,000, m = 11: after one retention 10 players are still needed (10,000)
        Fixture f = RetentionTestHelper.fixture(20_000L, 1_000L, 11, 15, 3, 1, 3, false);
        long a = f.team(0);

        // the whole purse is not above the remaining purse, but leaves nothing for the 10 players still needed
        assertProblem(retain(f.token(), f.id(), a, f.player(0), 20_000L), 409, "PURSE_CHECK_FAILED");
        assertAvailableNotRetained(f, f.player(0));

        // exactly the cap: 20,000 - 10 * 1,000
        assertRetainedPlayer(retain(f.token(), f.id(), a, f.player(0), 10_000L), 201, f.player(0), a, 10_000L);

        // now 10,000 left and 9 more needed after the next one: cap 1,000
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 2_000L), 409, "PURSE_CHECK_FAILED");
        assertAvailableNotRetained(f, f.player(1));
        retain(f.token(), f.id(), a, f.player(1), 1_000L).then().statusCode(201);
    }

    // ---------------------------------------------------------------- AC-7 / BR-7

    @Test
    @Tag("AC-7")
    @Tag("BR-7")
    void changingThePriceReturnsThePlayerWithTheNewPrice() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);

        assertRetainedPlayer(changePrice(f.token(), f.id(), a, p, 30_000L), 200, p, a, 30_000L);
        assertRetainedPlayer(player(f, p), p, a, 30_000L);
        List<Map<String, Object>> squad = listPlayersBySoldTeamId(f.token(), f.id(), a).path("$");
        assertThat(squad).hasSize(1);
        assertRetainedPlayer(squad.get(0), p, a, 30_000L);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-7")
    void raisingThePriceTakesTheDifferenceAndLoweringItRefundsIt() {
        // m = 1: the cap for another retention is the remaining purse
        Fixture f = fixture(1, 5, 3, 1, 3);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);
        changePrice(f.token(), f.id(), a, p, 30_000L).then().statusCode(200);

        // spent 30,000 -> remaining 70,000: 80,000 no longer fits
        assertProblem(retain(f.token(), f.id(), a, f.player(1), 80_000L), 409, "PURSE_CHECK_FAILED");

        // lowered to 10,000 -> remaining 90,000 fits exactly
        changePrice(f.token(), f.id(), a, p, 10_000L).then().statusCode(200);
        assertRetainedPlayer(retain(f.token(), f.id(), a, f.player(1), 90_000L), 201, f.player(1), a, 90_000L);
        assertProblem(retain(f.token(), f.id(), a, f.player(2), 1_000L), 409, "PURSE_CHECK_FAILED");
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-7")
    void releaseRefundsTheFullPriceAndMakesThePlayerAvailable() {
        Fixture f = fixture(1, 5, 3, 1, 2);
        long a = f.team(0);
        long p = f.player(0);
        retain(f.token(), f.id(), a, p, 20_000L).then().statusCode(201);
        changePrice(f.token(), f.id(), a, p, 30_000L).then().statusCode(200);

        Response released = release(f.token(), f.id(), a, p);
        released.then().statusCode(204);
        assertThat(released.asString()).isEmpty();
        assertAvailableNotRetained(f, p);
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), a).path("$")).isEmpty();

        // the whole budget is back
        assertRetainedPlayer(retain(f.token(), f.id(), a, f.player(1), 100_000L), 201, f.player(1), a, 100_000L);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-7")
    void releasedPlayerCanBeRetainedAgainByAnotherTeam() {
        Fixture f = fixture(2, 5, 3, 2, 1);
        long p = f.player(0);
        retain(f.token(), f.id(), f.team(0), p, 20_000L).then().statusCode(201);
        release(f.token(), f.id(), f.team(0), p).then().statusCode(204);
        assertRetainedPlayer(retain(f.token(), f.id(), f.team(1), p, 5_000L), 201, p, f.team(1), 5_000L);
        assertThat((List<?>) listPlayersBySoldTeamId(f.token(), f.id(), f.team(0)).path("$")).isEmpty();
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-7")
    @Tag("BR-6")
    void changedAndReleasedRetentionsShowInThePurseOnceLive() {
        // m = M = 2, two teams: R = 4; two retained at the end -> 2 needed; 5 players -> 3 available
        Fixture f = RetentionTestHelper.fixture(100_000L, 1_000L, 2, 2, 2, 2, 5, true);
        long a = f.team(0);
        long b = f.team(1);
        retain(f.token(), f.id(), a, f.player(0), 20_000L).then().statusCode(201);
        changePrice(f.token(), f.id(), a, f.player(0), 30_000L).then().statusCode(200);
        retain(f.token(), f.id(), b, f.player(1), 30_000L).then().statusCode(201);
        retain(f.token(), f.id(), b, f.player(2), 10_000L).then().statusCode(201);
        release(f.token(), f.id(), b, f.player(1)).then().statusCode(204);

        start(f.token(), f.id()).then().statusCode(200);

        assertPurse(f, a, 30_000L, 70_000L, 1);
        assertPurse(f, b, 10_000L, 90_000L, 1);
        assertThat(player(f, f.player(1)).get("status")).isEqualTo("AVAILABLE");
    }

    // ---------------------------------------------------------------- PLAYER_NOT_AVAILABLE / idempotency

    @Test
    @Tag("EDGE")
    @Tag("BR-3")
    void retainingAnAlreadyRetainedPlayerIsRefusedForAnyTeam() {
        Fixture f = fixture(1, 5, 3, 2, 2);
        long p = f.player(0);
        retain(f.token(), f.id(), f.team(0), p, 20_000L).then().statusCode(201);

        // the same request again, and the same player for B
        assertProblem(retain(f.token(), f.id(), f.team(0), p, 20_000L), 409, "PLAYER_NOT_AVAILABLE");
        assertProblem(retain(f.token(), f.id(), f.team(1), p, 20_000L), 409, "PLAYER_NOT_AVAILABLE");
        assertRetainedPlayer(player(f, p), p, f.team(0), 20_000L);

        // the repeat took nothing: A still has exactly 80,000
        assertRetainedPlayer(retain(f.token(), f.id(), f.team(0), f.player(1), 80_000L), 201, f.player(1), f.team(0),
                80_000L);
    }
}
