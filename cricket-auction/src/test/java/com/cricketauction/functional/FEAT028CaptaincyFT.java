package com.cricketauction.functional;

import static com.cricketauction.functional.CaptaincyTestHelper.CAPTAIN;
import static com.cricketauction.functional.CaptaincyTestHelper.VICE;
import static com.cricketauction.functional.CaptaincyTestHelper.assertCaptaincy;
import static com.cricketauction.functional.CaptaincyTestHelper.assertPlayerCaptaincy;
import static com.cricketauction.functional.CaptaincyTestHelper.assertRetainedWith;
import static com.cricketauction.functional.CaptaincyTestHelper.captainBody;
import static com.cricketauction.functional.CaptaincyTestHelper.changePriceOnly;
import static com.cricketauction.functional.CaptaincyTestHelper.changeTo;
import static com.cricketauction.functional.CaptaincyTestHelper.entry;
import static com.cricketauction.functional.CaptaincyTestHelper.retainAs;
import static com.cricketauction.functional.CaptaincyTestHelper.squadCaptaincy;
import static com.cricketauction.functional.RetentionTestHelper.assertAvailableNotRetained;
import static com.cricketauction.functional.RetentionTestHelper.assertValidationFailed;
import static com.cricketauction.functional.RetentionTestHelper.fixture;
import static com.cricketauction.functional.RetentionTestHelper.player;
import static com.cricketauction.functional.RetentionTestHelper.release;
import static com.cricketauction.functional.RetentionTestHelper.retainRaw;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-028 (Captain and vice-captain among retained players) black-box functional tests in DRAFT: AC-1..AC-4 with
 * BR-1..BR-4 and the response shape. Player and squad responses always carry {@code captaincy} (null when none).
 */
@Tag("FEAT-028")
class FEAT028CaptaincyFT extends FunctionalTestBase {

    /** Limit 3, two teams, six players, m = 2, M = 5, budget 100,000, minBid 1,000. */
    private static Fixture f() {
        return fixture(2, 5, 3, 2, 6);
    }

    // ---------------------------------------------------------------- AC-1

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void retainAsCaptainShowsInTheSquad() {
        Fixture f = f();
        long a = f.team(0);
        long p = f.player(0);

        assertRetainedWith(retainAs(f.token(), f, a, p, 20_000L, CAPTAIN), 201, p, a, 20_000L, CAPTAIN);

        assertRetainedWith(player(f, p), p, a, 20_000L, CAPTAIN);
        for (String token : new String[] {f.token(), null}) {
            assertThat(squadCaptaincy(token, f, a)).containsOnly(entry(p, CAPTAIN));
        }
        assertThat(squadCaptaincy(f, f.team(1))).isEmpty();
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void retainAsViceCaptainShowsInTheSquad() {
        Fixture f = f();
        long a = f.team(0);
        long p = f.player(0);

        assertRetainedWith(retainAs(f.token(), f, a, p, 20_000L, VICE), 201, p, a, 20_000L, VICE);

        assertRetainedWith(player(f, p), p, a, 20_000L, VICE);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(p, VICE));
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-3")
    void captainViceCaptainAndPlainPlayerLiveTogetherInOneSquad() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, VICE).then().statusCode(201);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(2), 10_000L, null), 201, f.player(2), a, 10_000L, null);

        Map<Long, String> squad = squadCaptaincy(f, a);
        assertThat(squad).hasSize(3);
        assertThat(squad).containsEntry(f.player(0), CAPTAIN);
        assertThat(squad).containsEntry(f.player(1), VICE);
        assertThat(squad).containsEntry(f.player(2), null);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-3")
    void eachTeamHasItsOwnCaptainAndViceCaptain() {
        Fixture f = f();
        retainAs(f.token(), f, f.team(0), f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, f.team(1), f.player(1), 10_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, f.team(0), f.player(2), 10_000L, VICE).then().statusCode(201);
        retainAs(f.token(), f, f.team(1), f.player(3), 10_000L, VICE).then().statusCode(201);

        assertThat(squadCaptaincy(f, f.team(0)))
                .containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(2), VICE));
        assertThat(squadCaptaincy(f, f.team(1)))
                .containsOnly(entry(f.player(1), CAPTAIN), entry(f.player(3), VICE));
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void retainWithNullOrMissingCaptaincyIsAPlainRetention() {
        Fixture f = f();
        long a = f.team(0);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(0), 10_000L, null), 201, f.player(0), a, 10_000L, null);

        Map<String, Object> body = captainBody(f.player(1), 10_000L, null);
        body.remove("captaincy");
        assertRetainedWith(retainRaw(f.token(), f.id(), a, body), 201, f.player(1), a, 10_000L, null);
        assertThat(squadCaptaincy(f, a)).containsOnlyKeys(f.player(0), f.player(1)).containsValue(null);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void captainPaysTheRetainedPriceAndCountsAgainstTheLimit() {
        // limit 2: a captain and a plain player fill it, so a vice-captain (slot free) is refused by the limit
        Fixture f = fixture(2, 5, 2, 1, 4);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, null).then().statusCode(201);

        assertProblem(retainAs(f.token(), f, a, f.player(2), 10_000L, VICE), 409, "RETENTION_LIMIT_REACHED");
        assertAvailableNotRetained(f, f.player(2));
        assertThat(squadCaptaincy(f, a)).hasSize(2);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void captainPriceIsTakenFromThePurseLikeAnyRetention() {
        // m = 2: after the captain at 20,000 a second retention may use all remaining 80,000 but not more
        Fixture f = fixture(2, 5, 3, 1, 3);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);

        assertProblem(retainAs(f.token(), f, a, f.player(1), 90_000L, null), 409, "PURSE_CHECK_FAILED");
        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 80_000L, VICE), 201, f.player(1), a, 80_000L, VICE);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void captainPriceAboveThePurseIsRefusedAndTheCaptainSlotStaysFree() {
        Fixture f = fixture(1, 5, 3, 1, 2);
        long a = f.team(0);
        assertProblem(retainAs(f.token(), f, a, f.player(0), 200_000L, CAPTAIN), 409, "PURSE_CHECK_FAILED");
        assertAvailableNotRetained(f, f.player(0));
        assertThat(squadCaptaincy(f, a)).isEmpty();

        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 100_000L, CAPTAIN), 201, f.player(1), a, 100_000L,
                CAPTAIN);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void captainPriceRulesApplyMinBidAndRoundPrices() {
        Fixture f = f();
        long a = f.team(0);
        for (long price : new long[] {500L, 0L, -1_000L, 1_001L}) {
            assertValidationFailed(retainAs(f.token(), f, a, f.player(0), price, CAPTAIN));
        }
        assertAvailableNotRetained(f, f.player(0));
        // the failed requests did not take the captain slot
        assertRetainedWith(retainAs(f.token(), f, a, f.player(0), 1_000L, CAPTAIN), 201, f.player(0), a, 1_000L,
                CAPTAIN);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void captaincyWithRetentionOffIsRefusedAndChangesNothing() {
        Fixture f = fixture(2, 5, null, 1, 2);
        assertProblem(retainAs(f.token(), f, f.team(0), f.player(0), 10_000L, CAPTAIN), 409, "RETENTION_NOT_ENABLED");
        assertAvailableNotRetained(f, f.player(0));
    }

    // ---------------------------------------------------------------- AC-2

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void secondCaptainOnRetainIsRefusedAndNothingIsTaken() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);

        assertProblem(retainAs(f.token(), f, a, f.player(1), 80_000L, CAPTAIN), 409, "CAPTAINCY_TAKEN");

        assertAvailableNotRetained(f, f.player(1));
        assertPlayerCaptaincy(f, f.player(0), CAPTAIN);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), CAPTAIN));
        // the refusal took no money and no retention slot: the same price now fits as a plain retention
        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 80_000L, null), 201, f.player(1), a, 80_000L, null);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void secondViceCaptainOnRetainIsRefused() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, VICE).then().statusCode(201);

        assertProblem(retainAs(f.token(), f, a, f.player(1), 10_000L, VICE), 409, "CAPTAINCY_TAKEN");

        assertAvailableNotRetained(f, f.player(1));
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), VICE));
        // the captain slot is independent of the vice-captain slot
        retainAs(f.token(), f, a, f.player(1), 10_000L, CAPTAIN).then().statusCode(201);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void changingAnotherPlayerToCaptainIsRefusedAndKeepsPriceAndBadges() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, null).then().statusCode(201);

        assertProblem(changeTo(f.token(), f, a, f.player(1), 30_000L, CAPTAIN), 409, "CAPTAINCY_TAKEN");

        // the whole change was refused: price and badge of both players are unchanged
        assertRetainedWith(player(f, f.player(1)), f.player(1), a, 10_000L, null);
        assertRetainedWith(player(f, f.player(0)), f.player(0), a, 20_000L, CAPTAIN);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void changingAnotherPlayerToViceCaptainIsRefused() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, VICE).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, null).then().statusCode(201);

        assertProblem(changeTo(f.token(), f, a, f.player(1), 10_000L, VICE), 409, "CAPTAINCY_TAKEN");

        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), VICE), entry(f.player(1), null));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void aPlayerCannotBeBothSoSwitchingToViceCaptainFreesTheCaptainSlot() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, null).then().statusCode(201);

        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 20_000L, VICE), 200, f.player(0), a, 20_000L, VICE);
        assertRetainedWith(changeTo(f.token(), f, a, f.player(1), 10_000L, CAPTAIN), 200, f.player(1), a, 10_000L,
                CAPTAIN);

        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), VICE), entry(f.player(1), CAPTAIN));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void switchingToViceCaptainWhileTheViceSlotIsTakenIsRefused() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, VICE).then().statusCode(201);

        assertProblem(changeTo(f.token(), f, a, f.player(0), 20_000L, VICE), 409, "CAPTAINCY_TAKEN");

        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), VICE));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void repeatingTheSameCaptaincyOnTheSamePlayerIsNotTaken() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);

        // price change that keeps the badge, then the very same request again
        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 30_000L, CAPTAIN), 200, f.player(0), a, 30_000L,
                CAPTAIN);
        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 30_000L, CAPTAIN), 200, f.player(0), a, 30_000L,
                CAPTAIN);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), CAPTAIN));
    }

    // ---------------------------------------------------------------- AC-3

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void clearingTheCaptainLeavesNoCaptainAndFreesTheSlot() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, null).then().statusCode(201);

        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 20_000L, null), 200, f.player(0), a, 20_000L, null);
        assertPlayerCaptaincy(f, f.player(0), null);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), null), entry(f.player(1), null));

        // another player can now become captain (moving the captaincy)
        assertRetainedWith(changeTo(f.token(), f, a, f.player(1), 10_000L, CAPTAIN), 200, f.player(1), a, 10_000L,
                CAPTAIN);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), null), entry(f.player(1), CAPTAIN));
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void clearingTheViceCaptainFreesTheSlotForAnotherPlayer() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 20_000L, VICE).then().statusCode(201);

        changeTo(f.token(), f, a, f.player(0), 20_000L, null).then().statusCode(200);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 10_000L, VICE), 201, f.player(1), a, 10_000L, VICE);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), null), entry(f.player(1), VICE));
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void settingCaptaincyOnAPlainRetainedPlayerAlongsideAPriceChange() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, null).then().statusCode(201);

        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 20_000L, CAPTAIN), 200, f.player(0), a, 20_000L,
                CAPTAIN);
        assertRetainedWith(player(f, f.player(0)), f.player(0), a, 20_000L, CAPTAIN);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void clearingAPlainPlayersCaptaincyIsHarmless() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, null).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, CAPTAIN).then().statusCode(201);

        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 10_000L, null), 200, f.player(0), a, 10_000L, null);
        // the other player's badge is untouched
        assertPlayerCaptaincy(f, f.player(1), CAPTAIN);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-3")
    void clearingOneTeamsCaptainDoesNotTouchTheOtherTeam() {
        Fixture f = f();
        retainAs(f.token(), f, f.team(0), f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, f.team(1), f.player(1), 10_000L, CAPTAIN).then().statusCode(201);

        changeTo(f.token(), f, f.team(0), f.player(0), 10_000L, null).then().statusCode(200);

        assertPlayerCaptaincy(f, f.player(1), CAPTAIN);
        assertThat(squadCaptaincy(f, f.team(1))).containsOnly(entry(f.player(1), CAPTAIN));
    }

    // ---------------------------------------------------------------- AC-4

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void releasingTheViceCaptainLeavesNoViceCaptain() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, VICE).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, null).then().statusCode(201);

        release(f.token(), f.id(), a, f.player(0)).then().statusCode(204);

        Map<String, Object> released = player(f, f.player(0));
        assertThat(released.get("status")).isEqualTo("AVAILABLE");
        assertThat(released.get("retained")).isEqualTo(false);
        assertCaptaincy(released, null);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(1), null));
        // the vice-captain slot is free again
        assertRetainedWith(changeTo(f.token(), f, a, f.player(1), 10_000L, VICE), 200, f.player(1), a, 10_000L, VICE);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void releasingTheCaptainFreesTheCaptainSlot() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);

        release(f.token(), f.id(), a, f.player(0)).then().statusCode(204);

        assertCaptaincy(player(f, f.player(0)), null);
        assertRetainedWith(retainAs(f.token(), f, a, f.player(1), 10_000L, CAPTAIN), 201, f.player(1), a, 10_000L,
                CAPTAIN);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void aReleasedCaptainIsRetainedAgainWithoutTheBadge() {
        Fixture f = f();
        long a = f.team(0);
        long p = f.player(0);
        retainAs(f.token(), f, a, p, 10_000L, CAPTAIN).then().statusCode(201);
        release(f.token(), f.id(), a, p).then().statusCode(204);

        // same team, no captaincy: the old badge does not come back
        assertRetainedWith(retainAs(f.token(), f, a, p, 10_000L, null), 201, p, a, 10_000L, null);
        release(f.token(), f.id(), a, p).then().statusCode(204);
        // another team gets a plain retention as well
        assertRetainedWith(retainAs(f.token(), f, f.team(1), p, 10_000L, null), 201, p, f.team(1), 10_000L, null);
        assertThat(squadCaptaincy(f, a)).isEmpty();
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void aReleasedCaptainCanBeRetainedAgainAsCaptain() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        release(f.token(), f.id(), a, f.player(0)).then().statusCode(204);

        assertRetainedWith(retainAs(f.token(), f, a, f.player(0), 20_000L, CAPTAIN), 201, f.player(0), a, 20_000L,
                CAPTAIN);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void releasingAPlainPlayerKeepsTheCaptainAndViceCaptain() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, VICE).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(2), 10_000L, null).then().statusCode(201);

        release(f.token(), f.id(), a, f.player(2)).then().statusCode(204);

        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), VICE));
    }

    // ---------------------------------------------------------------- validation

    @Test
    @Tag("EDGE")
    @Tag("BR-2")
    void unknownCaptaincyValuesAreRejectedOnRetainAndSetNothing() {
        Fixture f = f();
        long a = f.team(0);
        for (Object value : new Object[] {"KING", "captain", "Vice_Captain", "CAPTAIN,VICE_CAPTAIN", List.of(CAPTAIN)}) {
            assertValidationFailed(retainAs(f.token(), f, a, f.player(0), 10_000L, value));
        }
        assertAvailableNotRetained(f, f.player(0));
        assertThat(squadCaptaincy(f, a)).isEmpty();
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-2")
    void unknownCaptaincyValuesAreRejectedOnChangeAndKeepTheBadge() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        for (Object value : new Object[] {"KING", "captain", "CAPTAIN,VICE_CAPTAIN", List.of(VICE)}) {
            assertValidationFailed(changeTo(f.token(), f, a, f.player(0), 20_000L, value));
        }
        assertRetainedWith(player(f, f.player(0)), f.player(0), a, 10_000L, CAPTAIN);
    }

    // ---------------------------------------------------------------- user answers Q44..Q47

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void priceOnlyPutWithoutTheCaptaincyKeyKeepsTheBadge() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, a, f.player(1), 10_000L, VICE).then().statusCode(201);

        assertRetainedWith(changePriceOnly(f.token(), f, a, f.player(0), 20_000L), 200, f.player(0), a, 20_000L,
                CAPTAIN);
        assertRetainedWith(changePriceOnly(f.token(), f, a, f.player(1), 20_000L), 200, f.player(1), a, 20_000L, VICE);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), CAPTAIN), entry(f.player(1), VICE));
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void explicitNullWithAPriceChangeClearsTheBadgeButMissingKeyDoesNot() {
        Fixture f = f();
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);

        changePriceOnly(f.token(), f, a, f.player(0), 20_000L).then().statusCode(200);
        assertPlayerCaptaincy(f, f.player(0), CAPTAIN);

        assertRetainedWith(changeTo(f.token(), f, a, f.player(0), 20_000L, null), 200, f.player(0), a, 20_000L, null);
        assertThat(squadCaptaincy(f, a)).containsOnly(entry(f.player(0), null));
    }

    @Test
    @Tag("EDGE")
    @Tag("BR-2")
    void emptyStringCaptaincyIsRejectedOnRetainAndChange() {
        Fixture f = f();
        long a = f.team(0);
        assertValidationFailed(retainAs(f.token(), f, a, f.player(0), 10_000L, ""));
        assertAvailableNotRetained(f, f.player(0));

        retainAs(f.token(), f, a, f.player(1), 10_000L, CAPTAIN).then().statusCode(201);
        assertValidationFailed(changeTo(f.token(), f, a, f.player(1), 20_000L, ""));
        assertRetainedWith(player(f, f.player(1)), f.player(1), a, 10_000L, CAPTAIN);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void limitReachedWinsOverCaptaincyTaken() {
        Fixture f = fixture(2, 5, 1, 1, 3);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);

        assertProblem(retainAs(f.token(), f, a, f.player(1), 10_000L, CAPTAIN), 409, "RETENTION_LIMIT_REACHED");
        assertAvailableNotRetained(f, f.player(1));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void captaincyTakenWinsOverPurseCheckFailed() {
        Fixture f = fixture(1, 5, 3, 1, 3);
        long a = f.team(0);
        retainAs(f.token(), f, a, f.player(0), 10_000L, CAPTAIN).then().statusCode(201);

        assertProblem(retainAs(f.token(), f, a, f.player(1), 200_000L, CAPTAIN), 409, "CAPTAINCY_TAKEN");
        assertAvailableNotRetained(f, f.player(1));
    }
}
