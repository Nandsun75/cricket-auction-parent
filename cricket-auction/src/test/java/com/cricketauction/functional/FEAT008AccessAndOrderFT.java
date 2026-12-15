package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.eligible;
import static com.cricketauction.functional.StartAuctionTestHelper.live;
import static com.cricketauction.functional.StartAuctionTestHelper.setup;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.startPath;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 AC-13 (first part), AC-14 and BR-1, BR-2, BR-10: who may start, unknown ids, tokens, a second Start,
 * a deleted auction, the request body being ignored and the check order up to START_PRECONDITIONS_NOT_MET
 * (the bulk-job and one-LIVE-per-owner steps of the order are in FEAT008BulkJobFT and FEAT008OneLivePerOwnerFT).
 */
@Tag("FEAT-008")
class FEAT008AccessAndOrderFT extends FunctionalTestBase {

    private static final String OTHER_KEY = "some-other-key-that-is-long-enough-for-hs256-1234567890";

    private static String wrongKeyToken(String realToken, boolean forgedSub) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String iss = jwtPayload(realToken).str("iss");
        String sub = forgedSub ? randomForgedSub() : jwtPayload(realToken).str("sub");
        return signedJwt(OTHER_KEY, "{\"sub\":\"" + sub + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss
                + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
    }

    // ---------------------------------------------------------------- AC-13 second click

    @Test
    @Tag("AC-13")
    @Tag("BR-2")
    void startingALiveAuctionAgainIsNotStartableAndKeepsStartedAt() {
        Setup s = live();
        Response before = view(null, s.auctionId());

        Response again = start(s.token(), s.auctionId());
        assertProblem(again, 409, "AUCTION_NOT_STARTABLE");

        Response after = view(null, s.auctionId());
        assertThat((String) after.path("status")).isEqualTo("LIVE");
        assertThat((String) after.path("timing.startedAt")).isEqualTo(before.path("timing.startedAt"));
        assertThat((Object) after.path("version")).isEqualTo(before.path("version"));
    }

    // ---------------------------------------------------------------- AC-14 another user

    @Test
    @Tag("AC-14")
    void anotherUserCannotStartAnEligibleAuction() {
        Setup s = eligible();
        long version = auctionVersion(s.auctionId());
        TestUser b = registerUserAccount("Bala", "Murthy");

        assertProblem(start(b.accessToken(), s.auctionId()), 403, "NOT_AUCTION_OWNER");
        assertStillDraft(s.auctionId(), version);
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void aTeamOwnerOfTheAuctionCannotStartIt() {
        Setup s = eligible();
        long version = auctionVersion(s.auctionId());
        assertProblem(start(s.owner(0).accessToken(), s.auctionId()), 403, "NOT_AUCTION_OWNER");
        assertStillDraft(s.auctionId(), version);
    }

    // ---------------------------------------------------------------- AC-14 unknown ids

    @Test
    @Tag("AC-14")
    void unknownIdsAreNotFoundForAnyLoggedInUser() {
        TestUser a = registerUserAccount("Asha", "Rao");
        for (String id : List.of(unknownAuctionId(), "1", "123456789012")) {
            assertProblem(start(a.accessToken(), id), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void malformedIdsAreNotFound() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String twelve = unknownAuctionId();
        for (String id : List.of(twelve.substring(0, 11), twelve + "x", "0", "-1", "abc~def!ghi*")) {
            assertProblem(start(a.accessToken(), id), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void aDeletedAuctionIsNotFound() {
        Setup s = eligible();
        deleteAuction(s.token(), s.auctionId()).then().statusCode(204);
        assertProblem(start(s.token(), s.auctionId()), 404, "AUCTION_NOT_FOUND");
    }

    // ---------------------------------------------------------------- AC-14 tokens

    @Test
    @Tag("AC-14")
    void missingOrInvalidTokensAreUnauthenticatedBeforeAnyOtherCheck() throws Exception {
        Setup s = eligible();
        long version = auctionVersion(s.auctionId());
        String wrongKey = wrongKeyToken(s.token(), false);
        String forgedSub = wrongKeyToken(s.token(), true);

        for (String id : List.of(s.auctionId(), unknownAuctionId(), "1")) {
            assertProblem(given().post(startPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().header("Authorization", "Bearer abc.def.ghi").post(startPath(id)), 401,
                    "UNAUTHENTICATED");
            assertProblem(given().header("Authorization", "Bearer ").post(startPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().header("Authorization", "Basic YTpi").post(startPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().auth().oauth2(wrongKey).post(startPath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().auth().oauth2(forgedSub).post(startPath(id)), 401, "UNAUTHENTICATED");
        }
        assertStillDraft(s.auctionId(), version);
    }

    // ---------------------------------------------------------------- BR-1 body ignored

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void aJsonBodyIsIgnored() {
        Setup s = eligible();
        Response started = given().auth().oauth2(s.token())
                .contentType("application/json")
                .body("{\"status\":\"COMPLETED\",\"startedAt\":\"2020-01-01T00:00:00Z\",\"version\":99}")
                .post(startPath(s.auctionId()));
        started.then().statusCode(200);
        assertThat((String) started.path("status")).isEqualTo("LIVE");
        assertThat((String) started.path("timing.startedAt")).isNotEqualTo("2020-01-01T00:00:00Z");
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void invalidJsonIsIgnored() {
        Setup s = eligible();
        given().auth().oauth2(s.token())
                .contentType("application/json")
                .body("{not json")
                .post(startPath(s.auctionId()))
                .then()
                .statusCode(200);
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void otherContentTypesAreIgnored() {
        Setup plain = eligible();
        given().auth().oauth2(plain.token())
                .contentType("text/plain")
                .body("start please")
                .post(startPath(plain.auctionId()))
                .then()
                .statusCode(200);
        Setup xml = eligible();
        given().auth().oauth2(xml.token())
                .contentType("application/xml")
                .body("<start/>")
                .post(startPath(xml.auctionId()))
                .then()
                .statusCode(200);
    }

    // ---------------------------------------------------------------- BR-10 check order

    @Test
    @Tag("BR-10")
    void ownershipIsCheckedBeforeTheAuctionState() {
        Setup s = live();
        TestUser b = registerUserAccount("Bala", "Murthy");
        assertProblem(start(b.accessToken(), s.auctionId()), 403, "NOT_AUCTION_OWNER");
    }

    @Test
    @Tag("BR-10")
    void ownershipIsCheckedBeforeEligibility() {
        Setup s = setup(4, 5, 0, 0);
        TestUser b = registerUserAccount("Bala", "Murthy");
        assertProblem(start(b.accessToken(), s.auctionId()), 403, "NOT_AUCTION_OWNER");
    }

    @Test
    @Tag("BR-10")
    void notFoundComesBeforeOwnership() {
        TestUser b = registerUserAccount("Bala", "Murthy");
        assertProblem(start(b.accessToken(), unknownAuctionId()), 404, "AUCTION_NOT_FOUND");
    }
}
