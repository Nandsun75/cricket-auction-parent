package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_BUDGET;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_INCREMENT;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MAX_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_BID;
import static com.cricketauction.functional.LiveLotTestHelper.STANDARD_MIN_PLAYERS;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertLiveStateEnvelope;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoFullPhones;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.assertOpenLotBeforeBids;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.liveStatePath;
import static com.cricketauction.functional.LiveLotTestHelper.lotAuctionBody;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.teamsOf;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-007 AC-14 (and BR-6, BR-6a): public {@code GET /api/v1/auctions/{id}/live/state} across DRAFT, LIVE
 * (before put-up, with open lot, LIVE player add/remove count freshness, after Unsold), and COMPLETED, plus
 * unknown/malformed/deleted auction 404 and invalid/malformed token 401.
 */
@Tag("FEAT-007")
class FEAT007LiveStateFT extends FunctionalTestBase {

    @Test
    @Tag("AC-14")
    @Tag("BR-6")
    @Tag("BR-6a")
    void publicLiveStateTracksFullAuctionLifecycleAndLivePlayerCountChanges() {
        LiveFixture f = standardDraftFixture();
        TestUser b = registerUserAccount("Bala", "Nair");

        // Give T1 a logo in DRAFT to verify logoUrl in live/state across all statuses
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(f.token(), f.id(), f.team(0), logo, "t1.png", "image/png").then().statusCode(200);
        String expectedT1Logo = "/api/v1/auctions/" + f.id() + "/teams/" + f.team(0) + "/logo";

        // 1. DRAFT: anonymous & authenticated callers all see DRAFT, lot=null, maxBid/canBid=null, counts={7,0,0,0}
        Response draftAnon = given().header("X-Request-Id", "ft-feat007-state-draft").get(liveStatePath(f.id()));
        draftAnon.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat007-state-draft"));
        assertNoFullPhones(draftAnon, f, b);
        assertThat(draftAnon.asString()).doesNotContain("phoneMasked");
        Map<String, Object> draftState = stateMap(draftAnon);
        assertNoOpenLotState(draftState, "DRAFT", f, 7, 0, 0, 0);
        assertThat(teamsOf(draftState).get(0).get("logoUrl")).isEqualTo(expectedT1Logo);
        assertThat(teamsOf(draftState).get(1).get("logoUrl")).isNull();

        for (String token : Arrays.asList(f.token(), f.owner(0).accessToken(), b.accessToken())) {
            Response r = getLiveState(token, f.id());
            r.then().statusCode(200);
            assertNoOpenLotState(stateMap(r), "DRAFT", f, 7, 0, 0, 0);
        }

        // 2. LIVE (before any put-up): lot=null, maxBid/canBid=null, counts={7,0,0,0}
        start(f.token(), f.id()).then().statusCode(200);
        Response liveBeforeLot = getLiveState(null, f.id());
        liveBeforeLot.then().statusCode(200);
        assertNoOpenLotState(stateMap(liveBeforeLot), "LIVE", f, 7, 0, 0, 0);

        // 3. LIVE with open lot: matches put-up response for anonymous, auctioneer, owners, and unrelated user
        Response opened = putUp(f.token(), f.id());
        opened.then().statusCode(201);
        Map<String, Object> openedState = stateMap(opened);

        for (String token : Arrays.asList(
                null, f.token(), f.owner(0).accessToken(), f.owner(1).accessToken(), b.accessToken())) {
            Response liveRead = getLiveState(token, f.id());
            liveRead.then().statusCode(200);
            assertNoFullPhones(liveRead, f, b);
            Map<String, Object> readState = stateMap(liveRead);
            assertOpenLotBeforeBids(
                    readState, 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f, 13_000L, true, 6, 1, 0, 0);
            assertThat(lotOf(readState)).isEqualTo(lotOf(openedState));
        }

        // 4. Adding and removing an AVAILABLE player while LIVE updates counts immediately on GET /live/state
        long addedPlayerId = createPlayerId(
                f.token(), f.id(), validPlayerWithoutPhone("LateAdd", "Batsman", "BATSMAN", null));
        Response afterAdd = getLiveState(null, f.id());
        afterAdd.then().statusCode(200);
        Map<String, Object> afterAddState = stateMap(afterAdd);
        assertOpenLotBeforeBids(
                afterAddState, 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f, 13_000L, true, 7, 1, 0, 0);
        assertThat(lotIdOf(afterAddState)).isEqualTo(lotIdOf(openedState));

        deletePlayer(f.token(), f.id(), addedPlayerId).then().statusCode(204);
        Response afterDelete = getLiveState(null, f.id());
        afterDelete.then().statusCode(200);
        Map<String, Object> afterDeleteState = stateMap(afterDelete);
        assertOpenLotBeforeBids(
                afterDeleteState, 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f, 13_000L, true, 6, 1, 0, 0);
        assertThat(lotIdOf(afterDeleteState)).isEqualTo(lotIdOf(openedState));

        // 5. LIVE after Unsold: lot=null, maxBid/canBid=null, counts={6,0,0,1}
        unsold(f.token(), f.id(), lotIdOf(openedState), 0L).then().statusCode(200);
        Response afterUnsold = getLiveState(null, f.id());
        afterUnsold.then().statusCode(200);
        assertNoOpenLotState(stateMap(afterUnsold), "LIVE", f, 6, 0, 0, 1);

        // 6. COMPLETED: auctionStatus="COMPLETED", lot=null, maxBid/canBid=null, counts={0,0,0,7}
        complete(f.token(), f.id()).then().statusCode(200);
        for (String token : Arrays.asList(null, f.token(), f.owner(0).accessToken(), b.accessToken())) {
            Response afterComplete = getLiveState(token, f.id());
            afterComplete.then().statusCode(200);
            assertNoFullPhones(afterComplete, f, b);
            assertNoOpenLotState(stateMap(afterComplete), "COMPLETED", f, 0, 0, 0, 7);
        }
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void emptyDraftAuctionLiveStateReturnsEmptyTeamsAndZeroCounts() {
        TestUser a = freshAuctioneer();
        String auctionId = createAuctionId(
                a.accessToken(),
                lotAuctionBody(
                        STANDARD_BUDGET,
                        STANDARD_MIN_BID,
                        STANDARD_INCREMENT,
                        null,
                        STANDARD_MIN_PLAYERS,
                        STANDARD_MAX_PLAYERS));

        Response res = getLiveState(null, auctionId);
        res.then().statusCode(200);
        Map<String, Object> state = stateMap(res);
        assertLiveStateEnvelope(state, "DRAFT");
        assertThat(state.get("lot")).isNull();
        assertThat(teamsOf(state)).isEmpty();
        assertCounts(state, 0, 0, 0, 0);
    }

    @Test
    @Tag("AC-14")
    @Tag("BR-6a")
    void liveStateRejectsUnknownMalformedDeletedAuctionWith404AndInvalidTokensWith401() throws Exception {
        LiveFixture live = standardLiveFixture();
        LiveFixture draftToDelete = standardDraftFixture();
        String deletedId = draftToDelete.id();
        deleteAuction(draftToDelete.token(), deletedId).then().statusCode(204);

        // Unknown / malformed / deleted auction -> 404 AUCTION_NOT_FOUND (anonymous and authenticated)
        String twelve = unknownAuctionId();
        for (String badId : List.of(twelve, twelve.substring(0, 11), twelve + "x", "1", "0", "-1", deletedId)) {
            assertProblem(getLiveState(null, badId), 404, "AUCTION_NOT_FOUND");
            assertProblem(getLiveState(live.token(), badId), 404, "AUCTION_NOT_FOUND");
        }

        // Invalid / malformed / wrong-key / wrong-issuer / altered Bearer token on public GET /live/state -> 401 UNAUTHENTICATED
        String wrongKey = wrongKeyToken(live.token());
        String wrongIss = wrongIssuerToken(live.token());
        String altered = alteredPayloadToken(live.token());

        for (String id : List.of(live.id(), unknownAuctionId())) {
            for (String badAuth : List.of("Bearer abc.def.ghi", "Bearer ")) {
                assertProblem(
                        given().header("Authorization", badAuth).get(liveStatePath(id)), 401, "UNAUTHENTICATED");
            }
            assertProblem(getLiveState(wrongKey, id), 401, "UNAUTHENTICATED");
            assertProblem(getLiveState(wrongIss, id), 401, "UNAUTHENTICATED");
            assertProblem(getLiveState(altered, id), 401, "UNAUTHENTICATED");
        }
    }
}
