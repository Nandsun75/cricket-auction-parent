package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.LiveBiddingTestHelper.assertBidAlreadyLeadingEnvelope;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsPath;
import static com.cricketauction.functional.LiveBiddingTestHelper.lotVersionOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveBiddingTestHelper.soldPath;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardCompletedFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.OwnerInvitationTestHelper.version;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-023 AC-7, AC-10 (auth) and BR-1, BR-5, BR-6, BR-6a: who may bid and who may mark Sold across LIVE, DRAFT,
 * and COMPLETED auctions (including PENDING, REJECTED, and reassigned-away owners), 401 authentication checks,
 * 404 unknown/malformed/deleted auctions, 409 {@code NO_OPEN_LOT} &amp; {@code AUCTION_NOT_LIVE}, and full BR-5 /
 * BR-6a check-order precedence.
 */
@Tag("FEAT-023")
class FEAT023AccessAndCheckOrderFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-7: who may bid & DRAFT/COMPLETED/NO_OPEN_LOT

    @Test
    @Tag("AC-7")
    @Tag("BR-1")
    @Tag("BR-5")
    void auctioneerUnrelatedUserPendingAndRejectedOwnersReceive403NotTeamOwnerBeforeAuctionNotLive() {
        // 1. DRAFT auction with: T1/O1 (ACCEPTED), T2/O2 (ACCEPTED), T3/pendingOwner (PENDING), T4/rejectedOwner (REJECTED)
        LiveFixture draft = standardDraftFixture();
        TestUser pendingOwner = freshOwner();
        TestUser rejectedOwner = freshOwner();
        TestUser unrelatedB = registerUserAccount("Bala", "Menon");

        createTeamId(draft.token(), draft.id(), "Pending Team", pendingOwner.phone());
        long rejectedTeamId = createTeamId(draft.token(), draft.id(), "Rejected Team", rejectedOwner.phone());
        reject(rejectedOwner.accessToken(), draft.id(), rejectedTeamId).then().statusCode(200);

        String dummyLotId = UUID.randomUUID().toString();

        // On DRAFT: A, B, PENDING owner, REJECTED owner -> 403 NOT_TEAM_OWNER (BEFORE 409 AUCTION_NOT_LIVE per BR-1/BR-5)
        for (TestUser forbidden : List.of(draft.a(), unrelatedB, pendingOwner, rejectedOwner)) {
            assertProblem(bid(forbidden.accessToken(), draft.id(), dummyLotId, 0L, 1_000L), 403, "NOT_TEAM_OWNER");
        }
        // On DRAFT: ACCEPTED owners O1, O2 -> 409 AUCTION_NOT_LIVE
        assertProblem(bid(draft.owner(0).accessToken(), draft.id(), dummyLotId, 0L, 1_000L), 409, "AUCTION_NOT_LIVE");
        assertProblem(bid(draft.owner(1).accessToken(), draft.id(), dummyLotId, 0L, 1_000L), 409, "AUCTION_NOT_LIVE");

        // 2. LIVE auction: A, B, and a previously-rejected owner whose team was reassigned before start -> 403 NOT_TEAM_OWNER
        LiveFixture liveDraft = standardDraftFixture();
        TestUser formerRejected = freshOwner();
        TestUser replacementOwner = freshOwner();
        long reassignedTeamId = createTeamId(liveDraft.token(), liveDraft.id(), "Reassigned Team", formerRejected.phone());
        reject(formerRejected.accessToken(), liveDraft.id(), reassignedTeamId).then().statusCode(200);
        long teamVer = version(getTeam(liveDraft.token(), liveDraft.id(), reassignedTeamId).then().statusCode(200).extract().response());
        putTeam(
                        liveDraft.token(),
                        liveDraft.id(),
                        reassignedTeamId,
                        editTeamBody("Reassigned Team", replacementOwner.phone(), teamVer))
                .then()
                .statusCode(200);
        accept(replacementOwner.accessToken(), liveDraft.id(), reassignedTeamId).then().statusCode(200);
        // 3 teams with min=3, max=4 require 11 players to start (standardDraftFixture creates 7)
        addPlayers(liveDraft.token(), liveDraft.id(), 4);
        start(liveDraft.token(), liveDraft.id()).then().statusCode(200);

        // Before any lot is open: A, B, formerRejected -> 403 NOT_TEAM_OWNER (before NO_OPEN_LOT)
        for (TestUser forbidden : List.of(liveDraft.a(), unrelatedB, formerRejected)) {
            assertProblem(bid(forbidden.accessToken(), liveDraft.id(), dummyLotId, 0L, 1_000L), 403, "NOT_TEAM_OWNER");
        }
        // ACCEPTED owner with no open lot -> 409 NO_OPEN_LOT with embedded state
        Map<String, Object> noLotState = assertConflictWithState(
                bid(liveDraft.owner(0).accessToken(), liveDraft.id(), dummyLotId, 0L, 1_000L), "NO_OPEN_LOT");
        assertThat(noLotState.get("lot")).isNull();
        assertCounts(noLotState, 11, 0, 0, 0);

        // With an open lot: A, B, formerRejected -> 403 NOT_TEAM_OWNER; accepted owner with wrong lotId -> 409 NO_OPEN_LOT
        Map<String, Object> open = stateMap(putUp(liveDraft.token(), liveDraft.id()).then().statusCode(201).extract().response());
        String actualLotId = lotIdOf(open);
        for (TestUser forbidden : List.of(liveDraft.a(), unrelatedB, formerRejected)) {
            assertProblem(bid(forbidden.accessToken(), liveDraft.id(), actualLotId, 0L, 1_000L), 403, "NOT_TEAM_OWNER");
        }
        Map<String, Object> wrongLotState = assertConflictWithState(
                bid(liveDraft.owner(0).accessToken(), liveDraft.id(), UUID.randomUUID().toString(), 0L, 1_000L),
                "NO_OPEN_LOT");
        assertThat(lotIdOf(wrongLotState)).isEqualTo(actualLotId);

        // 3. COMPLETED auction: A, B -> 403 NOT_TEAM_OWNER; ACCEPTED owner -> 409 AUCTION_NOT_LIVE
        LiveFixture completed = standardCompletedFixture();
        for (TestUser forbidden : List.of(completed.a(), unrelatedB)) {
            assertProblem(bid(forbidden.accessToken(), completed.id(), dummyLotId, 0L, 1_000L), 403, "NOT_TEAM_OWNER");
        }
        assertProblem(bid(completed.owner(0).accessToken(), completed.id(), dummyLotId, 0L, 1_000L), 409, "AUCTION_NOT_LIVE");
    }

    // ------------------------------------------------------------------ AC-10 (auth): who may mark Sold

    @Test
    @Tag("AC-10")
    @Tag("BR-6")
    @Tag("BR-6a")
    void onlyAuctioneerMayMarkSoldAcrossLiveDraftAndCompletedAuctions() {
        LiveFixture draft = standardDraftFixture();
        LiveFixture live = standardLiveFixture();
        LiveFixture completed = standardCompletedFixture();
        TestUser b = registerUserAccount("Bala", "Sharma");
        String dummyLotId = UUID.randomUUID().toString();

        // DRAFT & COMPLETED: auctioneer gets 409 AUCTION_NOT_LIVE; O1, O2, B get 403 NOT_AUCTION_OWNER (before AUCTION_NOT_LIVE)
        assertProblem(sold(draft.token(), draft.id(), dummyLotId, 0L), 409, "AUCTION_NOT_LIVE");
        for (TestUser caller : List.of(draft.owner(0), draft.owner(1), b)) {
            assertProblem(sold(caller.accessToken(), draft.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }

        assertProblem(sold(completed.token(), completed.id(), dummyLotId, 0L), 409, "AUCTION_NOT_LIVE");
        for (TestUser caller : List.of(completed.owner(0), completed.owner(1), b)) {
            assertProblem(sold(caller.accessToken(), completed.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }

        // LIVE without open lot: O1, O2, B -> 403 NOT_AUCTION_OWNER
        for (TestUser caller : List.of(live.owner(0), live.owner(1), b)) {
            assertProblem(sold(caller.accessToken(), live.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }

        // LIVE with open lot and a bid: O1 (leading), O2, B -> 403 NOT_AUCTION_OWNER; lot stays open
        Map<String, Object> open = stateMap(putUp(live.token(), live.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        bid(live.owner(0).accessToken(), live.id(), lotId, 0L, 1_000L).then().statusCode(200);

        for (TestUser caller : List.of(live.owner(0), live.owner(1), b)) {
            assertProblem(sold(caller.accessToken(), live.id(), lotId, 1L), 403, "NOT_AUCTION_OWNER");
            assertProblem(sold(caller.accessToken(), live.id(), lotId, 99L), 403, "NOT_AUCTION_OWNER");
            assertProblem(sold(caller.accessToken(), live.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }
        assertThat(lotIdOf(stateMap(getLiveState(null, live.id()).then().statusCode(200).extract().response())))
                .isEqualTo(lotId);
    }

    // ------------------------------------------------------------------ AC-7 & AC-10: 401 & 404

    @Test
    @Tag("AC-7")
    @Tag("AC-10")
    @Tag("BR-5")
    @Tag("BR-6a")
    void missingMalformedOrForgedTokensReturn401BeforeAnyOtherCheckOnBidsAndSold() throws Exception {
        LiveFixture f = standardLiveFixture();
        String validBidJson = "{\"lotId\":\"" + UUID.randomUUID() + "\",\"version\":0,\"amount\":1000}";
        String validSoldJson = "{\"lotId\":\"" + UUID.randomUUID() + "\",\"version\":0}";
        String wrongKey = wrongKeyToken(f.token());
        String wrongIss = wrongIssuerToken(f.token());
        String altered = alteredPayloadToken(f.token());

        for (String id : List.of(f.id(), unknownAuctionId())) {
            // No token, even with wrong content-type or invalid JSON -> 401 first
            assertProblem(given().contentType("text/plain").body("bad").post(bidsPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().contentType(ContentType.JSON).body("{}").post(bidsPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().contentType("text/plain").body("bad").post(soldPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().contentType(ContentType.JSON).body("{}").post(soldPath(id)), 401, "UNAUTHENTICATED");

            for (String badAuth : List.of("Bearer abc.def.ghi", "Bearer ", "Basic YTpi")) {
                assertProblem(
                        given().header("Authorization", badAuth)
                                .contentType(ContentType.JSON)
                                .body(validBidJson)
                                .post(bidsPath(id)),
                        401,
                        "UNAUTHENTICATED");
                assertProblem(
                        given().header("Authorization", badAuth)
                                .contentType(ContentType.JSON)
                                .body(validSoldJson)
                                .post(soldPath(id)),
                        401,
                        "UNAUTHENTICATED");
            }

            for (String badJwt : List.of(wrongKey, wrongIss, altered)) {
                assertProblem(bid(badJwt, id, validBidJson), 401, "UNAUTHENTICATED");
                assertProblem(sold(badJwt, id, validSoldJson), 401, "UNAUTHENTICATED");
            }
        }
    }

    @Test
    @Tag("AC-7")
    @Tag("AC-10")
    @Tag("BR-5")
    @Tag("BR-6a")
    void unknownMalformedAndDeletedAuctionIdsReturn404AuctionNotFound() {
        LiveFixture draft = standardDraftFixture();
        String deletedId = draft.id();
        deleteAuction(draft.token(), deletedId).then().statusCode(204);

        String twelve = unknownAuctionId();
        String dummyLotId = UUID.randomUUID().toString();
        for (String badId : List.of(twelve, twelve.substring(0, 11), twelve + "x", "1", "0", "-1", deletedId)) {
            assertProblem(bid(draft.owner(0).accessToken(), badId, dummyLotId, 0L, 1_000L), 404, "AUCTION_NOT_FOUND");
            assertProblem(sold(draft.token(), badId, dummyLotId, 0L), 404, "AUCTION_NOT_FOUND");
        }
    }

    // ------------------------------------------------------------------ BR-5 & BR-6a check order

    @Test
    @Tag("BR-5")
    @Tag("BR-6a")
    void checkOrderPrecedenceHoldsForBothBidsAndSold() {
        LiveFixture draft = standardDraftFixture();
        LiveFixture live = standardLiveFixture();
        TestUser b = registerUserAccount("Bala", "Verma");

        // 415 UNSUPPORTED_MEDIA_TYPE before 400 / 404 / 403 / 409
        for (String id : List.of(unknownAuctionId(), draft.id(), live.id())) {
            assertProblem(
                    given().auth().oauth2(b.accessToken()).contentType("text/plain").body("{}").post(bidsPath(id)),
                    415,
                    "UNSUPPORTED_MEDIA_TYPE");
            assertProblem(
                    given().auth().oauth2(b.accessToken()).contentType("text/plain").body("{}").post(soldPath(id)),
                    415,
                    "UNSUPPORTED_MEDIA_TYPE");
        }

        // 400 VALIDATION_FAILED before 404 / 403 / 409
        for (String id : List.of(unknownAuctionId(), draft.id(), live.id())) {
            assertProblem(bid(b.accessToken(), id, "{}"), 400, "VALIDATION_FAILED");
            assertProblem(sold(b.accessToken(), id, "{}"), 400, "VALIDATION_FAILED");
        }

        // Open a lot and let O1 bid 1,000 -> version = 1, leading = T1
        Map<String, Object> open = stateMap(putUp(live.token(), live.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        bid(live.owner(0).accessToken(), live.id(), lotId, 0L, 1_000L).then().statusCode(200);

        // BR-5: NO_OPEN_LOT before ALREADY_LEADING (leading O1 sends wrong lotId -> 409 NO_OPEN_LOT)
        Map<String, Object> wrongLotByLeader = assertConflictWithState(
                bid(live.owner(0).accessToken(), live.id(), UUID.randomUUID().toString(), 1L, 1_500L), "NO_OPEN_LOT");
        assertThat(lotIdOf(wrongLotByLeader)).isEqualTo(lotId);

        // BR-5: ALREADY_LEADING before BID_OUTDATED and INVALID_BID_AMOUNT
        // Leading O1 sends stale version 0 AND off-grid amount -500 -> still 200 ALREADY_LEADING!
        Map<String, Object> leadingStaleInvalid = assertBidAlreadyLeadingEnvelope(
                bid(live.owner(0).accessToken(), live.id(), lotId, 0L, -500L));
        assertThat(lotVersionOf(leadingStaleInvalid)).isEqualTo(1L);

        // BR-5: BID_OUTDATED before INVALID_BID_AMOUNT (non-leading O2 sends stale version 0 AND invalid amount 1,200 -> 409 BID_OUTDATED)
        Map<String, Object> outdatedBeforeInvalid = assertConflictWithState(
                bid(live.owner(1).accessToken(), live.id(), lotId, 0L, 1_200L), "BID_OUTDATED");
        assertThat(lotVersionOf(outdatedBeforeInvalid)).isEqualTo(1L);

        // BR-5: BID_OUTDATED with future version (5) also returns 409 BID_OUTDATED with state
        Map<String, Object> futureVersion = assertConflictWithState(
                bid(live.owner(1).accessToken(), live.id(), lotId, 5L, 1_500L), "BID_OUTDATED");
        assertThat(lotVersionOf(futureVersion)).isEqualTo(1L);
    }
}
