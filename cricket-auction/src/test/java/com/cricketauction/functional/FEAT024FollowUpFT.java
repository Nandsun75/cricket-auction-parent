package com.cricketauction.functional;

import static com.cricketauction.functional.FEAT024PickNextPlayerFT.created;
import static com.cricketauction.functional.FEAT024PickNextPlayerFT.liveState;
import static com.cricketauction.functional.FEAT024PickNextPlayerFT.playerStatus;
import static com.cricketauction.functional.FEAT024PickNextPlayerFT.putUpChosen;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotsPath;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-024 follow-up after the user's answers Q62 and Q63 (2026-12-19): BR-3 (the open-lot check runs before the
 * player checks), BR-6 and AC-7 (how {@code playerId} is read), AC-5 (choosing the IN_BIDDING player of the open
 * lot gives 409 LOT_ALREADY_OPEN). Uses the fixtures of FEAT024PickNextPlayerFT.
 */
@Tag("FEAT-024")
class FEAT024FollowUpFT extends FunctionalTestBase {

    private static Response postRaw(LiveFixture f, String contentType, String body) {
        return authed(f.token()).contentType(contentType).body(body).post(lotsPath(f.id()));
    }

    private static void assertNothingOpened(LiveFixture f, long seqBefore) {
        Map<String, Object> after = liveState(f);
        assertNoOpenLotState(after, "LIVE", f, 7, 0, 0, 0);
        assertThat(seqOf(after)).isEqualTo(seqBefore);
    }

    // ------------------------------------------------------------------ Q62: AC-5 / BR-3

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void choosingTheInBiddingPlayerOfTheOpenLotIsLotAlreadyOpen() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(1);
        Map<String, Object> open = created(putUpChosen(f.token(), f.id(), p));
        long seqBefore = seqOf(liveState(f));

        Map<String, Object> state = assertConflictWithState(putUpChosen(f.token(), f.id(), p), "LOT_ALREADY_OPEN");

        assertThat(lotIdOf(state)).isEqualTo(lotIdOf(open));
        assertThat(lotPlayerIdOf(state)).isEqualTo(p);
        assertThat(playerStatus(f, p)).isEqualTo("IN_BIDDING");
        assertThat(seqOf(liveState(f))).isEqualTo(seqBefore);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-3")
    void theOpenLotCheckComesBeforeThePlayerChecks() {
        LiveFixture f = standardLiveFixture();
        created(putUpChosen(f.token(), f.id(), f.player(0)));

        // an unknown player and a malformed id are still answered by the open lot
        assertConflictWithState(putUpChosen(f.token(), f.id(), 99_999_999L), "LOT_ALREADY_OPEN");
        assertConflictWithState(putUpChosen(f.token(), f.id(), 0), "LOT_ALREADY_OPEN");
        assertConflictWithState(putUpChosen(f.token(), f.id(), "abc"), "LOT_ALREADY_OPEN");
    }

    @Test
    @Tag("BR-6")
    @Tag("BR-3")
    void ownerAndLiveChecksComeBeforeThePlayerChecks() {
        LiveFixture f = standardLiveFixture();
        assertProblem(putUpChosen(freshAuctioneer().accessToken(), f.id(), 0), 403, "NOT_AUCTION_OWNER");

        LiveFixture draft = standardDraftFixture();
        assertProblem(putUpChosen(draft.token(), draft.id(), 0), 409, "AUCTION_NOT_LIVE");
        assertProblem(putUpChosen(draft.token(), draft.id(), "abc"), 409, "AUCTION_NOT_LIVE");
    }

    // ------------------------------------------------------------------ Q63: AC-7 / BR-6

    @Test
    @Tag("AC-7")
    @Tag("BR-6")
    void zeroNegativeTextUuidAndOutOfRangeIdsAreNotFoundAndOpenNoLot() {
        LiveFixture f = standardLiveFixture();
        long seqBefore = seqOf(liveState(f));
        List<Object> notFound = Arrays.asList(
                0,
                -1,
                -9_000_000_000L,
                "0",
                "-1",
                "abc",
                "12abc",
                "123e4567-e89b-12d3-a456-426614174000",
                new BigInteger("99999999999999999999999"),
                "99999999999999999999999");

        for (Object id : notFound) {
            Response res = putUpChosen(f.token(), f.id(), id);
            assertThat(res.statusCode()).as("playerId %s: %s", id, res.asString()).isEqualTo(404);
            assertProblem(res, 404, "PLAYER_NOT_FOUND");
        }

        assertNothingOpened(f, seqBefore);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-6")
    void decimalBooleanArrayAndObjectPlayerIdsAreValidationFailedAndOpenNoLot() {
        LiveFixture f = standardLiveFixture();
        long seqBefore = seqOf(liveState(f));
        List<String> bodies = List.of(
                "{\"playerId\": 1.5}",
                "{\"playerId\": true}",
                "{\"playerId\": false}",
                "{\"playerId\": []}",
                "{\"playerId\": [1]}",
                "{\"playerId\": {}}",
                "{\"playerId\": {\"id\": 1}}");

        for (String body : bodies) {
            Response res = postRaw(f, "application/json", body);
            assertThat(res.statusCode()).as("body %s: %s", body, res.asString()).isEqualTo(400);
            assertProblem(res, 400, "VALIDATION_FAILED");
        }

        assertNothingOpened(f, seqBefore);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-6")
    void invalidJsonAndNonObjectBodiesAreValidationFailedAndOpenNoLot() {
        LiveFixture f = standardLiveFixture();
        long seqBefore = seqOf(liveState(f));
        List<String> bodies = List.of("{\"playerId\": ", "{not json}", "[]", "[1]", "42", "\"abc\"", "true");

        for (String body : bodies) {
            Response res = postRaw(f, "application/json", body);
            assertThat(res.statusCode()).as("body %s: %s", body, res.asString()).isEqualTo(400);
            assertProblem(res, 400, "VALIDATION_FAILED");
        }

        assertNothingOpened(f, seqBefore);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-6")
    void nullPlayerIdPutsUpARandomAvailablePlayer() {
        LiveFixture f = standardLiveFixture();

        Map<String, Object> state = created(putUpChosen(f.token(), f.id(), null));

        assertThat(f.playerIds()).contains(lotPlayerIdOf(state));
        assertThat(playerStatus(f, lotPlayerIdOf(state))).isEqualTo("IN_BIDDING");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void jsonNullBodyAndNonJsonContentTypePutUpARandomPlayer() {
        LiveFixture jsonNull = standardLiveFixture();
        Map<String, Object> a = created(postRaw(jsonNull, "application/json", "null"));
        assertThat(jsonNull.playerIds()).contains(lotPlayerIdOf(a));

        LiveFixture text = standardLiveFixture();
        Map<String, Object> b = created(postRaw(text, ContentType.TEXT.toString(), "playerId=1"));
        assertThat(text.playerIds()).contains(lotPlayerIdOf(b));
    }

    @Test
    @Tag("BR-6")
    @Tag("AC-1")
    void aStringOfDigitsPicksThatPlayer() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(3);

        Map<String, Object> state = created(putUpChosen(f.token(), f.id(), String.valueOf(p)));

        assertThat(lotPlayerIdOf(state)).isEqualTo(p);
        assertThat(playerStatus(f, p)).isEqualTo("IN_BIDDING");
    }

    @Test
    @Tag("BR-6")
    @Tag("AC-1")
    void aPositiveIntegerPicksThatPlayer() {
        LiveFixture f = standardLiveFixture();
        long p = f.player(4);

        Map<String, Object> state = created(putUpChosen(f.token(), f.id(), p));

        assertThat(lotPlayerIdOf(state)).isEqualTo(p);
    }
}
