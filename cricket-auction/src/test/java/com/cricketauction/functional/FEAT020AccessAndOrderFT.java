package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.draftFixture;
import static com.cricketauction.functional.FEAT019MakePlayerAvailableFT.makeAvailable;
import static com.cricketauction.functional.FEAT019MakePlayerAvailableFT.putUpAndMarkUnsold;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerCardTestHelper.cardOf;
import static com.cricketauction.functional.PlayerCardTestHelper.cardPath;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
import static com.cricketauction.functional.PlayerCardTestHelper.historyOf;
import static com.cricketauction.functional.PlayerCardTestHelper.num;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-020 (Player card with bid history) access and errors: AC-5 409 {@code AUCTION_NOT_COMPLETED} for DRAFT and
 * LIVE (also for a player already sold while LIVE), AC-6 404 {@code AUCTION_NOT_FOUND} / {@code PLAYER_NOT_FOUND},
 * AC-8 401 for invalid tokens, BR-7 check order, and BR-5 for a player made available again and never sold.
 */
@Tag("FEAT-020")
class FEAT020AccessAndOrderFT extends FunctionalTestBase {

    private static void assertNotCompleted(Response response) {
        assertProblem(response, 409, "AUCTION_NOT_COMPLETED");
        assertThat(num(response.path("status"))).isEqualTo(409L);
    }

    // ------------------------------------------------------------------ AC-5 & BR-2

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void draftAuctionReturns409AuctionNotCompletedForEveryCaller() {
        Fixture f = draftFixture();
        TestUser b = registerUserAccount("Bala", "Viewer");
        for (String token : new String[] {null, f.token(), f.owner(0).accessToken(), b.accessToken()}) {
            assertNotCompleted(getCard(token, f.id(), f.player(0)));
            assertNotCompleted(getCard(token, f.id(), f.player(3)));
        }
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void liveAuctionReturns409ForPlayersOnTheBlockSoldAlreadyUnsoldAndNotYetPutUp() {
        LiveFixture f = standardLiveFixture();

        // before any lot
        assertNotCompleted(getCard(null, f.id(), f.player(0)));

        // a lot that is sold while the auction stays LIVE
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        long soldPlayer = lotPlayerIdOf(open);
        long opening = num(lotOf(open).get("openingPrice"));
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, opening).then().statusCode(200);
        // the open lot with a bid on it
        assertNotCompleted(getCard(null, f.id(), soldPlayer));
        assertNotCompleted(getCard(f.token(), f.id(), soldPlayer));
        sold(f.token(), f.id(), lotId, 1L).then().statusCode(200);
        assertNotCompleted(getCard(null, f.id(), soldPlayer));
        assertNotCompleted(getCard(f.owner(0).accessToken(), f.id(), soldPlayer));

        // a player marked unsold while LIVE
        long unsoldPlayer = putUpAndMarkUnsold(f);
        assertNotCompleted(getCard(null, f.id(), unsoldPlayer));

        // a player never put up
        for (long id : f.playerIds()) {
            if (id != soldPlayer && id != unsoldPlayer) {
                assertNotCompleted(getCard(f.token(), f.id(), id));
                break;
            }
        }

        // once completed the same calls answer 200
        complete(f.token(), f.id()).then().statusCode(200);
        assertThat(cardOf(getCard(null, f.id(), soldPlayer)).get("result")).isEqualTo("SOLD");
        assertThat(cardOf(getCard(null, f.id(), unsoldPlayer)).get("result")).isEqualTo("UNSOLD");
    }

    // ------------------------------------------------------------------ AC-6 & BR-1

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void unknownNumericAndDeletedAuctionIdsReturn404AuctionNotFound() {
        Fixture done = completedFixture();
        Fixture toDelete = draftFixture();
        deleteAuction(toDelete.token(), toDelete.id()).then().statusCode(204);

        for (String token : new String[] {null, done.token()}) {
            assertProblem(getCard(token, unknownAuctionId(), done.player(0)), 404, "AUCTION_NOT_FOUND");
            assertProblem(getCard(token, "1", done.player(0)), 404, "AUCTION_NOT_FOUND");
            assertProblem(getCard(token, toDelete.id(), toDelete.player(0)), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void unknownNonNumericAndAnotherAuctionsPlayerReturn404PlayerNotFound() {
        Fixture f = completedFixture();
        Fixture other = completedFixture();

        for (String token : new String[] {null, f.token()}) {
            for (String bad : List.of("99999", "abc")) {
                assertProblem(getCard(token, f.id(), bad), 404, "PLAYER_NOT_FOUND");
            }
            // a player of another (completed) auction, both ways round
            assertProblem(getCard(token, f.id(), other.player(0)), 404, "PLAYER_NOT_FOUND");
            assertProblem(getCard(token, other.id(), f.player(0)), 404, "PLAYER_NOT_FOUND");
        }
        // the real players still answer 200
        cardOf(getCard(null, f.id(), f.player(0)));
        cardOf(getCard(null, other.id(), other.player(0)));
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    @Tag("BA-PENDING")
    void idsThatAreNotPositiveWholeNumbersReturn404PlayerNotFound() {
        Fixture f = completedFixture();
        for (String bad : List.of("0", "-1", "1.5", "99999999999999999999", "1e3")) {
            assertProblem(getCard(null, f.id(), bad), 404, "PLAYER_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void playerDeletedInDraftReturns404PlayerNotFoundAfterCompletion() {
        Fixture f = draftFixture();
        long extra = createPlayerId(
                f.token(), f.id(), validPlayerWithoutPhone("Gone" + letters(3), "Player", "BOWLER", null));
        assertThat(deletePlayer(f.token(), f.id(), extra).statusCode()).isBetween(200, 204);
        start(f.token(), f.id()).then().statusCode(200);
        complete(f.token(), f.id()).then().statusCode(200);

        assertProblem(getCard(null, f.id(), extra), 404, "PLAYER_NOT_FOUND");
        cardOf(getCard(null, f.id(), f.player(0)));
    }

    // ------------------------------------------------------------------ AC-8 & BR-1

    @Test
    @Tag("AC-8")
    @Tag("BR-1")
    void invalidOrForgedTokensReturn401WhileAValidTokenGetsTheAnonymousBody() throws Exception {
        Fixture f = completedFixture();
        String path = cardPath(f.id(), f.player(0));
        List<String> badHeaders = List.of(
                "Bearer abc.def.ghi",
                "Bearer ",
                "Bearer " + wrongKeyToken(f.token()),
                "Bearer " + wrongIssuerToken(f.token()),
                "Bearer " + alteredPayloadToken(f.token()));
        for (String header : badHeaders) {
            assertProblem(given().header("Authorization", header).get(path), 401, "UNAUTHENTICATED");
        }

        Map<String, Object> anon = cardOf(getCard(null, f.id(), f.player(0)));
        assertThat(cardOf(getCard(f.token(), f.id(), f.player(0)))).isEqualTo(anon);
    }

    // ------------------------------------------------------------------ BR-7 check order

    @Test
    @Tag("BR-7")
    void checkOrderIs401Then404AuctionThen409Then404PlayerThen200() {
        Fixture draft = draftFixture();
        Fixture done = completedFixture();
        String bearer = "Bearer abc.def.ghi";

        // 401 beats 404 AUCTION_NOT_FOUND, 409 and 404 PLAYER_NOT_FOUND
        assertProblem(given().header("Authorization", bearer).get(cardPath(unknownAuctionId(), "abc")), 401,
                "UNAUTHENTICATED");
        assertProblem(given().header("Authorization", bearer).get(cardPath(draft.id(), "abc")), 401,
                "UNAUTHENTICATED");
        assertProblem(given().header("Authorization", bearer).get(cardPath(done.id(), "abc")), 401,
                "UNAUTHENTICATED");

        // 404 AUCTION_NOT_FOUND beats PLAYER_NOT_FOUND
        assertProblem(getCard(null, unknownAuctionId(), "abc"), 404, "AUCTION_NOT_FOUND");
        assertProblem(getCard(null, unknownAuctionId(), "99999"), 404, "AUCTION_NOT_FOUND");

        // 409 beats PLAYER_NOT_FOUND
        assertProblem(getCard(null, draft.id(), "abc"), 409, "AUCTION_NOT_COMPLETED");
        assertProblem(getCard(null, draft.id(), "99999"), 409, "AUCTION_NOT_COMPLETED");
        assertProblem(getCard(null, draft.id(), done.player(0)), 409, "AUCTION_NOT_COMPLETED");

        // then PLAYER_NOT_FOUND, then 200
        assertProblem(getCard(null, done.id(), "99999"), 404, "PLAYER_NOT_FOUND");
        cardOf(getCard(null, done.id(), done.player(0)));
    }

    // ------------------------------------------------------------------ BR-4 / BR-5: made available, never sold

    @Test
    @Tag("BR-4")
    @Tag("BR-5")
    void playerMarkedUnsoldThenMadeAvailableAndNeverSoldIsUnsoldWithEmptyHistory() {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);
        makeAvailable(f.token(), f.id(), p).then().statusCode(200);
        complete(f.token(), f.id()).then().statusCode(200);

        Map<String, Object> card = cardOf(getCard(null, f.id(), p));
        assertThat(card.get("result")).isEqualTo("UNSOLD");
        assertThat(historyOf(card)).isEmpty();
        assertThat(num(card.get("bidCount"))).isZero();
        assertThat(card).containsEntry("soldPrice", null).containsEntry("soldTeam", null);
        assertThat(card.get("basePrice")).isNull();
        assertThat(num(card.get("openingPrice"))).isEqualTo(f.minBid());
    }
}
