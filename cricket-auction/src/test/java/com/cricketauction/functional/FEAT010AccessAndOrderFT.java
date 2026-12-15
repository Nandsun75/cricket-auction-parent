package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.CompleteAuctionTestHelper.assertStillLive;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completePath;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.draftFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-010 AC-6 and BR-1, BR-11: who may complete an auction, unknown/malformed/deleted auction ids, missing or
 * invalid tokens, and the check order (401 -> 404 -> 403 -> 409).
 */
@Tag("FEAT-010")
class FEAT010AccessAndOrderFT extends FunctionalTestBase {

    private static final String OTHER_KEY = "some-other-key-that-is-long-enough-for-hs256-1234567890";

    private static String wrongKeyToken(String realToken, boolean forgedSub) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String iss = jwtPayload(realToken).str("iss");
        String sub = forgedSub ? randomForgedSub() : jwtPayload(realToken).str("sub");
        return signedJwt(
                OTHER_KEY,
                "{\"sub\":\"" + sub + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss + "\",\"iat\":" + now
                        + ",\"exp\":" + (now + 600) + "}");
    }

    // ---------------------------------------------------------------- AC-6 non-owner

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void anotherUserCannotCompleteLiveAuction() {
        Fixture f = liveFixture();
        long versionBefore = f.version();
        TestUser b = registerUserAccount("Bala", "Murthy");

        assertProblem(complete(b.accessToken(), f.id()), 403, "NOT_AUCTION_OWNER");
        assertStillLive(f.id(), versionBefore);
        assertThat((List<?>) listPlayersByStatus(f.token(), f.id(), "AVAILABLE").path("$")).hasSize(4);
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void aTeamOwnerOfTheAuctionCannotCompleteIt() {
        Fixture f = liveFixture();
        long versionBefore = f.version();

        assertProblem(complete(f.owner(0).accessToken(), f.id()), 403, "NOT_AUCTION_OWNER");
        assertStillLive(f.id(), versionBefore);
    }

    // ---------------------------------------------------------------- AC-6 unknown / malformed / deleted ids

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void unknownIdsReturnAuctionNotFound() {
        TestUser a = registerUserAccount("Asha", "Rao");
        for (String id : List.of(unknownAuctionId(), "1", "123456789012")) {
            assertProblem(complete(a.accessToken(), id), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void malformedAndDeletedAuctionIdsReturnAuctionNotFound() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String twelve = unknownAuctionId();
        for (String id : List.of(twelve.substring(0, 11), twelve + "x", "0", "-1", "abc~def!ghi*")) {
            assertProblem(complete(a.accessToken(), id), 404, "AUCTION_NOT_FOUND");
        }

        Fixture draft = draftFixture();
        deleteAuction(draft.token(), draft.id()).then().statusCode(204);
        assertProblem(complete(draft.token(), draft.id()), 404, "AUCTION_NOT_FOUND");
    }

    // ---------------------------------------------------------------- AC-6 auth tokens

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void missingOrInvalidTokensAreUnauthenticatedBeforeAnyOtherCheck() throws Exception {
        Fixture f = liveFixture();
        long versionBefore = f.version();
        String wrongKey = wrongKeyToken(f.token(), false);
        String forgedSub = wrongKeyToken(f.token(), true);

        for (String id : List.of(f.id(), unknownAuctionId(), "1")) {
            assertProblem(given().post(completePath(id)), 401, "UNAUTHENTICATED");
            assertProblem(
                    given().header("Authorization", "Bearer abc.def.ghi").post(completePath(id)),
                    401,
                    "UNAUTHENTICATED");
            assertProblem(given().header("Authorization", "Bearer ").post(completePath(id)), 401, "UNAUTHENTICATED");
            assertProblem(
                    given().header("Authorization", "Basic YTpi").post(completePath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().auth().oauth2(wrongKey).post(completePath(id)), 401, "UNAUTHENTICATED");
            assertProblem(given().auth().oauth2(forgedSub).post(completePath(id)), 401, "UNAUTHENTICATED");
        }
        assertStillLive(f.id(), versionBefore);
    }

    // ---------------------------------------------------------------- BR-11 check order

    @Test
    @Tag("BR-11")
    void ownershipIsCheckedBeforeAuctionState() {
        TestUser b = registerUserAccount("Bala", "Murthy");

        Fixture draft = draftFixture();
        assertProblem(complete(b.accessToken(), draft.id()), 403, "NOT_AUCTION_OWNER");

        Fixture completed = completedFixture();
        assertProblem(complete(b.accessToken(), completed.id()), 403, "NOT_AUCTION_OWNER");
    }

    @Test
    @Tag("BR-11")
    void notFoundComesBeforeOwnership() {
        TestUser b = registerUserAccount("Bala", "Murthy");
        assertProblem(complete(b.accessToken(), unknownAuctionId()), 404, "AUCTION_NOT_FOUND");
    }
}
