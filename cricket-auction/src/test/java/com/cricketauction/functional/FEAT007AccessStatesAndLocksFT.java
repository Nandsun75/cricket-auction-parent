package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.assertStillLive;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveLotTestHelper.assertConflictWithState;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotsPath;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardCompletedFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.LiveLotTestHelper.unsoldPath;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongRoleToken;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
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
 * FEAT-007 AC-9..AC-12 (and BR-1, BR-5, BR-9, BR-10, BR-11): authorization and roles (O1/O2/B, missing/invalid
 * tokens, wrong role, unknown/deleted auction), BR-5 and BR-10 check orders, DRAFT and COMPLETED state rejection,
 * player edit/photo/delete locks while IN_BIDDING and UNSOLD, and Complete blocked while a lot is open.
 */
@Tag("FEAT-007")
class FEAT007AccessStatesAndLocksFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-9: who may act, auth & unknown auction

    @Test
    @Tag("AC-9")
    @Tag("BR-1")
    @Tag("BR-9")
    void teamOwnersAndOtherUsersCannotPutUpOrMarkUnsold() {
        LiveFixture f = standardLiveFixture();
        TestUser o1 = f.owner(0);
        TestUser o2 = f.owner(1);
        TestUser b = registerUserAccount("Bala", "Murthy");

        // Before any lot is open: O1, O2, B -> 403 NOT_AUCTION_OWNER on both endpoints
        String dummyLotId = UUID.randomUUID().toString();
        for (TestUser caller : List.of(o1, o2, b)) {
            assertProblem(putUp(caller.accessToken(), f.id()), 403, "NOT_AUCTION_OWNER");
            assertProblem(unsold(caller.accessToken(), f.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }
        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                7,
                0,
                0,
                0);

        // With an open lot: O1, O2, B still get 403 NOT_AUCTION_OWNER (before LOT_ALREADY_OPEN / NO_OPEN_LOT / BID_OUTDATED)
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String openLotId = lotIdOf(openState);
        for (TestUser caller : List.of(o1, o2, b)) {
            assertProblem(putUp(caller.accessToken(), f.id()), 403, "NOT_AUCTION_OWNER");
            assertProblem(unsold(caller.accessToken(), f.id(), openLotId, 0L), 403, "NOT_AUCTION_OWNER");
            assertProblem(unsold(caller.accessToken(), f.id(), openLotId, 99L), 403, "NOT_AUCTION_OWNER");
            assertProblem(unsold(caller.accessToken(), f.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }

        // Open lot is completely untouched
        assertThat(lotIdOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response())))
                .isEqualTo(openLotId);
    }

    @Test
    @Tag("AC-9")
    @Tag("BR-1")
    @Tag("BR-5")
    @Tag("BR-9")
    @Tag("BR-10")
    void missingMalformedOrForgedTokensReturn401AndWrongRoleReturns403Forbidden() throws Exception {
        LiveFixture f = standardLiveFixture();
        String validUnsoldJson = "{\"lotId\":\"" + UUID.randomUUID() + "\",\"version\":0}";
        String wrongKey = wrongKeyToken(f.token());
        String wrongIss = wrongIssuerToken(f.token());
        String viewerRole = wrongRoleToken(f.token(), "VIEWER");
        String emptyRoles = wrongRoleToken(f.token(), null);

        // 401 UNAUTHENTICATED before 415/400/404 on both real and unknown auctions
        for (String id : List.of(f.id(), unknownAuctionId())) {
            assertProblem(given().post(lotsPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(
                    given().contentType("text/plain").body("not-json").post(unsoldPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(
                    given().contentType(ContentType.JSON).body("{}").post(unsoldPath(id)), 401, "UNAUTHENTICATED");

            for (String badAuth : List.of("Bearer abc.def.ghi", "Bearer ", "Basic YTpi")) {
                assertProblem(given().header("Authorization", badAuth).post(lotsPath(id)), 401, "UNAUTHENTICATED");
                assertProblem(
                        given().header("Authorization", badAuth)
                                .contentType(ContentType.JSON)
                                .body(validUnsoldJson)
                                .post(unsoldPath(id)),
                        401,
                        "UNAUTHENTICATED");
            }

            for (String badJwt : List.of(wrongKey, wrongIss)) {
                assertProblem(putUp(badJwt, id), 401, "UNAUTHENTICATED");
                assertProblem(unsold(badJwt, id, validUnsoldJson), 401, "UNAUTHENTICATED");
            }

            // Valid signature + issuer without AUCTIONEER role -> 403 FORBIDDEN (before 415/400/404)
            for (String nonAuctioneerJwt : List.of(viewerRole, emptyRoles)) {
                assertProblem(putUp(nonAuctioneerJwt, id), 403, "FORBIDDEN");
                assertProblem(
                        given().auth().oauth2(nonAuctioneerJwt)
                                .contentType("text/plain")
                                .body("not-json")
                                .post(unsoldPath(id)),
                        403,
                        "FORBIDDEN");
                assertProblem(unsold(nonAuctioneerJwt, id, validUnsoldJson), 403, "FORBIDDEN");
            }
        }
    }

    @Test
    @Tag("AC-9")
    @Tag("BR-1")
    @Tag("BR-9")
    void unknownMalformedAndDeletedAuctionIdsReturn404AuctionNotFound() {
        LiveFixture draft = standardDraftFixture();
        String deletedId = draft.id();
        deleteAuction(draft.token(), deletedId).then().statusCode(204);

        String twelve = unknownAuctionId();
        String dummyLotId = UUID.randomUUID().toString();
        for (String badId : List.of(twelve, twelve.substring(0, 11), twelve + "x", "1", "0", "-1", deletedId)) {
            assertProblem(putUp(draft.token(), badId), 404, "AUCTION_NOT_FOUND");
            assertProblem(unsold(draft.token(), badId, dummyLotId, 0L), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-9")
    @Tag("BR-5")
    @Tag("BR-10")
    void checkOrderHoldsForBothPutUpAndUnsold() {
        LiveFixture draft = standardDraftFixture();
        LiveFixture completed = standardCompletedFixture();
        LiveFixture live = standardLiveFixture();
        TestUser o1 = draft.owner(0);
        TestUser b = registerUserAccount("Bala", "Iyer");
        String dummyLotId = UUID.randomUUID().toString();

        // BR-10: 415 UNSUPPORTED_MEDIA_TYPE before 400/404/403/409
        for (String id : List.of(unknownAuctionId(), draft.id(), live.id())) {
            assertProblem(
                    given().auth().oauth2(b.accessToken())
                            .contentType("text/plain")
                            .body("{}")
                            .post(unsoldPath(id)),
                    415,
                    "UNSUPPORTED_MEDIA_TYPE");
        }

        // BR-10: 400 VALIDATION_FAILED before 404/403/409
        for (String id : List.of(unknownAuctionId(), draft.id(), live.id())) {
            assertProblem(unsold(b.accessToken(), id, "{}"), 400, "VALIDATION_FAILED");
            assertProblem(unsold(b.accessToken(), id, "{\"lotId\":\"\",\"version\":-1}"), 400, "VALIDATION_FAILED");
        }

        // BR-5 & BR-10: 403 NOT_AUCTION_OWNER before 409 AUCTION_NOT_LIVE (DRAFT & COMPLETED)
        for (TestUser nonOwner : List.of(o1, b)) {
            assertProblem(putUp(nonOwner.accessToken(), draft.id()), 403, "NOT_AUCTION_OWNER");
            assertProblem(unsold(nonOwner.accessToken(), draft.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
            assertProblem(putUp(nonOwner.accessToken(), completed.id()), 403, "NOT_AUCTION_OWNER");
            assertProblem(unsold(nonOwner.accessToken(), completed.id(), dummyLotId, 0L), 403, "NOT_AUCTION_OWNER");
        }

        // BR-5: 409 LOT_ALREADY_OPEN before 409 NO_PLAYER_AVAILABLE when the 7th (last) player is IN_BIDDING
        for (int i = 0; i < 6; i++) {
            Map<String, Object> s = stateMap(putUp(live.token(), live.id()).then().statusCode(201).extract().response());
            unsold(live.token(), live.id(), lotIdOf(s), 0L).then().statusCode(200);
        }
        Map<String, Object> seventhLot =
                stateMap(putUp(live.token(), live.id()).then().statusCode(201).extract().response());
        String seventhLotId = lotIdOf(seventhLot);
        // Now available == 0 AND a lot is open: put-up MUST return LOT_ALREADY_OPEN, not NO_PLAYER_AVAILABLE
        Map<String, Object> alreadyOpenState = assertConflictWithState(putUp(live.token(), live.id()), "LOT_ALREADY_OPEN");
        assertThat(lotIdOf(alreadyOpenState)).isEqualTo(seventhLotId);

        // BR-10: 409 NO_OPEN_LOT before 409 BID_OUTDATED when BOTH lotId AND version are wrong
        Map<String, Object> wrongLotAndVersionState =
                assertConflictWithState(unsold(live.token(), live.id(), UUID.randomUUID().toString(), 99L), "NO_OPEN_LOT");
        assertThat(lotIdOf(wrongLotAndVersionState)).isEqualTo(seventhLotId);
    }

    // ------------------------------------------------------------------ AC-10: DRAFT and COMPLETED rejected

    @Test
    @Tag("AC-10")
    @Tag("BR-2")
    @Tag("BR-5")
    @Tag("BR-10")
    void draftAndCompletedAuctionsRejectPutUpAndUnsoldWithAuctionNotLive() {
        LiveFixture draft = standardDraftFixture();
        long draftVersion = auctionVersion(draft.id());
        String dummyLotId = UUID.randomUUID().toString();

        assertProblem(putUp(draft.token(), draft.id()), 409, "AUCTION_NOT_LIVE");
        assertProblem(unsold(draft.token(), draft.id(), dummyLotId, 0L), 409, "AUCTION_NOT_LIVE");
        assertStillDraft(draft.id(), draftVersion);

        LiveFixture completed = standardCompletedFixture();
        assertProblem(putUp(completed.token(), completed.id()), 409, "AUCTION_NOT_LIVE");
        assertProblem(unsold(completed.token(), completed.id(), dummyLotId, 0L), 409, "AUCTION_NOT_LIVE");
        assertNoOpenLotState(
                stateMap(getLiveState(null, completed.id()).then().statusCode(200).extract().response()),
                "COMPLETED",
                completed,
                0,
                0,
                0,
                7);
    }

    // ------------------------------------------------------------------ AC-11: Player locks (IN_BIDDING & UNSOLD)

    @Test
    @Tag("AC-11")
    @Tag("BR-11")
    void playerInBiddingCannotBeEditedDeletedOrPhotographedWhileAvailablePlayerCanAndUnsoldPlayerIsLocked() {
        LiveFixture f = standardLiveFixture();

        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        long inBiddingId = lotPlayerIdOf(openState);
        long availableId = f.playerIds().stream().filter(id -> id != inBiddingId).findFirst().orElseThrow();

        // Snapshot P (IN_BIDDING)
        Map<String, Object> pBefore =
                getPlayer(f.token(), f.id(), inBiddingId).then().statusCode(200).extract().path("$");
        assertThat(pBefore.get("status")).isEqualTo("IN_BIDDING");
        long pVersion = ((Number) pBefore.get("version")).longValue();

        // Edit P -> 409 PLAYER_IN_BIDDING
        Map<String, Object> editP =
                editPlayerBody(validPlayerWithoutPhone("Renamed", "Bidding", "ALL_ROUNDER", 2_000L), pVersion);
        assertProblem(putPlayer(f.token(), f.id(), inBiddingId, editP), 409, "PLAYER_IN_BIDDING");

        // Upload photo for P -> 409 PLAYER_IN_BIDDING
        assertProblem(
                putPhoto(f.token(), f.id(), inBiddingId, validSmallJpeg(), "p.jpg", "image/jpeg"),
                409,
                "PLAYER_IN_BIDDING");

        // Delete P -> 409 PLAYER_IN_BIDDING
        assertProblem(deletePlayer(f.token(), f.id(), inBiddingId), 409, "PLAYER_IN_BIDDING");

        // P is completely unchanged
        Map<String, Object> pAfterBlocked =
                getPlayer(f.token(), f.id(), inBiddingId).then().statusCode(200).extract().path("$");
        assertThat(pAfterBlocked).isEqualTo(pBefore);

        // Editing and uploading photo for another AVAILABLE player -> 200
        Map<String, Object> qBefore =
                getPlayer(f.token(), f.id(), availableId).then().statusCode(200).extract().path("$");
        long qVersion = ((Number) qBefore.get("version")).longValue();
        Map<String, Object> editQ =
                editPlayerBody(validPlayerWithoutPhone("EditedAvail", "Star", "BOWLER", 2_000L), qVersion);
        putPlayer(f.token(), f.id(), availableId, editQ).then().statusCode(200);
        putPhoto(f.token(), f.id(), availableId, validSmallJpeg(), "q.jpg", "image/jpeg").then().statusCode(200);

        // Mark P UNSOLD -> 200
        unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
        Map<String, Object> pUnsold =
                getPlayer(f.token(), f.id(), inBiddingId).then().statusCode(200).extract().path("$");
        assertThat(pUnsold.get("status")).isEqualTo("UNSOLD");
        long pUnsoldVersion = ((Number) pUnsold.get("version")).longValue();

        // Editing, uploading photo, or deleting an UNSOLD player -> 409 PLAYER_LOCKED with playerStatus = "UNSOLD"
        Map<String, Object> editUnsold =
                editPlayerBody(validPlayerWithoutPhone("TryEdit", "Unsold", "BATSMAN", 2_000L), pUnsoldVersion);
        Response editUnsoldRes = putPlayer(f.token(), f.id(), inBiddingId, editUnsold);
        assertProblem(editUnsoldRes, 409, "PLAYER_LOCKED");
        assertThat((String) editUnsoldRes.path("playerStatus")).isEqualTo("UNSOLD");

        Response photoUnsoldRes = putPhoto(f.token(), f.id(), inBiddingId, validSmallJpeg(), "u.jpg", "image/jpeg");
        assertProblem(photoUnsoldRes, 409, "PLAYER_LOCKED");
        assertThat((String) photoUnsoldRes.path("playerStatus")).isEqualTo("UNSOLD");

        Response deleteUnsoldRes = deletePlayer(f.token(), f.id(), inBiddingId);
        assertProblem(deleteUnsoldRes, 409, "PLAYER_LOCKED");
        assertThat((String) deleteUnsoldRes.path("playerStatus")).isEqualTo("UNSOLD");

        // UNSOLD player is completely unchanged
        Map<String, Object> pUnsoldAfter =
                getPlayer(f.token(), f.id(), inBiddingId).then().statusCode(200).extract().path("$");
        assertThat(pUnsoldAfter).isEqualTo(pUnsold);
    }

    // ------------------------------------------------------------------ AC-12: Complete blocked while lot open

    @Test
    @Tag("AC-12")
    @Tag("BR-11")
    void completeIsBlockedWhileLotOpenAndSucceedsAfterUnsoldKeepingUnsoldPlayerVersionUnchanged() {
        LiveFixture f = standardLiveFixture();
        long auctionVersionBefore = auctionVersion(f.id());

        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);
        long pickedId = lotPlayerIdOf(openState);
        long otherAvailableId = f.playerIds().stream().filter(id -> id != pickedId).findFirst().orElseThrow();

        // While lot open, POST /complete -> 409 BIDDING_IN_PROGRESS and auction stays LIVE with lot open
        assertProblem(complete(f.token(), f.id()), 409, "BIDDING_IN_PROGRESS");
        assertStillLive(f.id(), auctionVersionBefore);
        assertThat(lotIdOf(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response())))
                .isEqualTo(lotId);

        // Mark player UNSOLD -> 200
        unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
        Map<String, Object> pickedAfterUnsold =
                getPlayer(f.token(), f.id(), pickedId).then().statusCode(200).extract().path("$");
        assertThat(pickedAfterUnsold.get("status")).isEqualTo("UNSOLD");
        long pickedVersionAfterUnsold = ((Number) pickedAfterUnsold.get("version")).longValue();

        Map<String, Object> otherBeforeComplete =
                getPlayer(f.token(), f.id(), otherAvailableId).then().statusCode(200).extract().path("$");
        assertThat(otherBeforeComplete.get("status")).isEqualTo("AVAILABLE");
        long otherVersionBeforeComplete = ((Number) otherBeforeComplete.get("version")).longValue();

        // Now POST /complete -> 200 COMPLETED
        complete(f.token(), f.id()).then().statusCode(200);

        // Previously UNSOLD player stays UNSOLD with its version unchanged (per FEAT-010)
        Map<String, Object> pickedAfterComplete =
                getPlayer(f.token(), f.id(), pickedId).then().statusCode(200).extract().path("$");
        assertThat(pickedAfterComplete.get("status")).isEqualTo("UNSOLD");
        assertThat(((Number) pickedAfterComplete.get("version")).longValue()).isEqualTo(pickedVersionAfterUnsold);

        // Previously AVAILABLE player transitioned to UNSOLD with version + 1
        Map<String, Object> otherAfterComplete =
                getPlayer(f.token(), f.id(), otherAvailableId).then().statusCode(200).extract().path("$");
        assertThat(otherAfterComplete.get("status")).isEqualTo("UNSOLD");
        assertThat(((Number) otherAfterComplete.get("version")).longValue()).isEqualTo(otherVersionBeforeComplete + 1);

        // GET /live/state reflects COMPLETED
        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "COMPLETED",
                f,
                0,
                0,
                0,
                7);
    }
}
