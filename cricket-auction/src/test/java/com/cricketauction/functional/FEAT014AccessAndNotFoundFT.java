package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.PlayerTestHelper.validJpegOfExactSize;
import static com.cricketauction.functional.PlayerTestHelper.validPng;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.TeamLogoTestHelper.OVER_MAX_LOGO_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.assertProblem;
import static com.cricketauction.functional.TeamLogoTestHelper.assertStoredLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.getLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.logoPath;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-014 AC-7, AC-8, BR-1 & BR-9: access control (non-owner B, team owner O1 pending & accepted,
 * missing/malformed/forged tokens on PUT and GET, public GET without token), not-found auction and
 * team IDs (unknown, non-numeric, zero, negative, cross-auction), and BR-9 check precedence.
 */
@Tag("FEAT-014")
class FEAT014AccessAndNotFoundFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-7 (access & auth)

    @Test
    @Tag("AC-7")
    void anotherUserAndTeamOwnerCannotUploadOrReplaceLogoAndLeaveTeamUnchanged() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        byte[] png = validPng();
        byte[] jpeg = validSmallJpeg();

        // While T1 has no logo: B and PENDING team owner O1 both get 403 NOT_AUCTION_OWNER
        assertProblem(
                putLogo(b.accessToken(), auctionId, t1, jpeg, "b.jpg", "image/jpeg"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putLogo(o1.accessToken(), auctionId, t1, jpeg, "o1.jpg", "image/jpeg"),
                403,
                "NOT_AUCTION_OWNER");

        getTeam(auctionId, t1).then().statusCode(200).body("logoUrl", nullValue()).body("version", equalTo(0));
        assertProblem(getLogo(auctionId, t1), 404, "LOGO_NOT_FOUND");

        // O1 accepts the invitation (E1-Q76: accepted team owner still cannot upload or replace logo)
        accept(o1.accessToken(), auctionId, t1).then().statusCode(200).body("owner.status", equalTo("ACCEPTED"));

        // A uploads JPEG logo
        putLogo(a.accessToken(), auctionId, t1, jpeg, "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200);
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);

        // B and ACCEPTED team owner O1 attempt to replace logo -> 403 NOT_AUCTION_OWNER, JPEG unchanged
        assertProblem(
                putLogo(b.accessToken(), auctionId, t1, png, "b.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putLogo(o1.accessToken(), auctionId, t1, png, "o1.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);
    }

    @Test
    @Tag("AC-7")
    void missingMalformedOrForgedTokensReturn401OnUploadAndInvalidTokensReturn401OnPublicGet() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        byte[] jpeg = validSmallJpeg();
        putLogo(a.accessToken(), auctionId, t1, jpeg, "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200);

        // No token on upload -> 401 UNAUTHENTICATED
        Response noTokenPut = given().multiPart("file", "hawks.jpg", jpeg, "image/jpeg")
                .put(logoPath(auctionId, t1));
        assertProblem(noTokenPut, 401, "UNAUTHENTICATED");

        // No token on GET -> 200 with image bytes
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);

        // Construct malformed / forged / wrong-key / wrong-issuer / tampered tokens
        long now = Instant.now().getEpochSecond();
        String validPayload = "{\"sub\":\"" + randomForgedSub() + "\",\"iss\":\"cricket-auction\","
                + "\"roles\":[\"AUCTIONEER\"],\"iat\":" + now + ",\"exp\":" + (now + 600) + "}";
        String wrongKeyJwt = signedJwt("wrong-key-that-is-at-least-32-bytes-long-for-hs256", validPayload);
        String wrongIssuerJwt = signedJwt(
                JWT_SECRET,
                "{\"sub\":\"" + randomForgedSub() + "\",\"iss\":\"other-issuer\","
                        + "\"roles\":[\"AUCTIONEER\"],\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");

        String[] parts = a.accessToken().split("\\.");
        String alteredPayload = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(jwtPayload(a.accessToken())
                        .raw()
                        .replace(jwtPayload(a.accessToken()).str("sub"), randomForgedSub())
                        .getBytes(StandardCharsets.UTF_8));
        String alteredJwt = parts[0] + "." + alteredPayload + "." + parts[2];

        for (String badAuthHeader : List.of(
                "Bearer abc.def.ghi",
                "Bearer ",
                "Bearer " + wrongKeyJwt,
                "Bearer " + alteredJwt,
                "Bearer " + wrongIssuerJwt)) {
            // PUT .../logo with invalid token -> 401 UNAUTHENTICATED
            Response badPut = given().header("Authorization", badAuthHeader)
                    .multiPart("file", "hawks.png", validPng(), "image/png")
                    .put(logoPath(auctionId, t1));
            assertProblem(badPut, 401, "UNAUTHENTICATED");

            // GET .../logo with invalid token -> 401 UNAUTHENTICATED
            Response badGet = given().header("Authorization", badAuthHeader).get(logoPath(auctionId, t1));
            assertProblem(badGet, 401, "UNAUTHENTICATED");
        }

        // Non-Bearer auth header on protected PUT -> 401 UNAUTHENTICATED
        Response basicPut = given().header("Authorization", "Basic dXNlcjpwYXNz")
                .multiPart("file", "hawks.png", validPng(), "image/png")
                .put(logoPath(auctionId, t1));
        assertProblem(basicPut, 401, "UNAUTHENTICATED");

        // Original logo unchanged
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);
    }

    // ------------------------------------------------------------------ AC-8 (not found)

    @Test
    @Tag("AC-8")
    void unknownAuctionIdsReturn404AuctionNotFoundForUploadAndRead() {
        TestUser a = registerUserAccount("Asha", "Rao");
        byte[] jpeg = validSmallJpeg();

        for (String badAuctionId : List.of(unknownAuctionId(), "1")) {
            assertProblem(
                    putLogo(a.accessToken(), badAuctionId, 1L, jpeg, "hawks.jpg", "image/jpeg"),
                    404,
                    "AUCTION_NOT_FOUND");
            assertProblem(getLogo(badAuctionId, 1L), 404, "AUCTION_NOT_FOUND");
            assertProblem(getLogo(a.accessToken(), badAuctionId, 1L), 404, "AUCTION_NOT_FOUND");
        }
    }

    @Test
    @Tag("AC-8")
    void unknownMalformedNonPositiveAndForeignTeamIdsReturn404TeamNotFoundForUploadAndRead() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", "Reddy");

        String auctionA1 = createDraftAuction(a);
        String auctionA2 = createDraftAuction(a);
        String auctionB = createDraftAuction(b);

        long teamInA2 = createTeamId(a.accessToken(), auctionA2, "Other Own Team", o1.phone());
        long teamInB = createTeamId(b.accessToken(), auctionB, "Foreign Team", o2.phone());
        // Give both foreign teams logos to prove cross-auction GET cannot leak another auction's logo
        putLogo(a.accessToken(), auctionA2, teamInA2, validSmallJpeg(), "a2.jpg", "image/jpeg")
                .then()
                .statusCode(200);
        putLogo(b.accessToken(), auctionB, teamInB, validPng(), "b.png", "image/png")
                .then()
                .statusCode(200);

        byte[] jpeg = validSmallJpeg();
        for (Object badTeamId : List.of(999_999_999L, "abc", 0, -1, teamInA2, teamInB)) {
            assertProblem(
                    putLogo(a.accessToken(), auctionA1, badTeamId, jpeg, "hawks.jpg", "image/jpeg"),
                    404,
                    "TEAM_NOT_FOUND");
            assertProblem(getLogo(auctionA1, badTeamId), 404, "TEAM_NOT_FOUND");
            assertProblem(getLogo(a.accessToken(), auctionA1, badTeamId), 404, "TEAM_NOT_FOUND");
        }
    }

    // ------------------------------------------------------------------ BR-9 (check order)

    @Test
    @Tag("AC-7")
    @Tag("AC-8")
    @Tag("EDGE")
    void uploadAndReadEnforceBr9CheckPrecedence() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        String missingAuction = unknownAuctionId();

        // Upload: 401 before 415 and before 404
        assertProblem(
                given().contentType(ContentType.JSON).body("{}").put(logoPath(auctionId, t1)),
                401,
                "UNAUTHENTICATED");
        assertProblem(
                given().multiPart("file", "h.jpg", validSmallJpeg(), "image/jpeg")
                        .put(logoPath(missingAuction, 999_999L)),
                401,
                "UNAUTHENTICATED");

        // Upload: 415 before 404 AUCTION_NOT_FOUND and before 403 NOT_AUCTION_OWNER
        assertProblem(
                given().auth()
                        .oauth2(b.accessToken())
                        .contentType(ContentType.JSON)
                        .body("{}")
                        .put(logoPath(missingAuction, 999_999L)),
                415,
                "UNSUPPORTED_MEDIA_TYPE");
        assertProblem(
                given().auth()
                        .oauth2(b.accessToken())
                        .contentType(ContentType.JSON)
                        .body("{}")
                        .put(logoPath(auctionId, t1)),
                415,
                "UNSUPPORTED_MEDIA_TYPE");

        // Upload: 400 VALIDATION_FAILED (missing file) before 404 AUCTION_NOT_FOUND & 403 NOT_AUCTION_OWNER
        given().auth()
                .oauth2(b.accessToken())
                .multiPart("other", "h.jpg", validSmallJpeg(), "image/jpeg")
                .put(logoPath(missingAuction, 999_999L))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("file"));
        given().auth()
                .oauth2(b.accessToken())
                .multiPart("other", "h.jpg", validSmallJpeg(), "image/jpeg")
                .put(logoPath(auctionId, t1))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("file"));

        // Upload: 400 LOGO_INVALID_TYPE before 404 AUCTION_NOT_FOUND & 403 NOT_AUCTION_OWNER
        assertProblem(
                putLogo(b.accessToken(), missingAuction, 999_999L, samplePdf(), "doc.pdf", "application/pdf"),
                400,
                "LOGO_INVALID_TYPE");
        assertProblem(
                putLogo(b.accessToken(), auctionId, t1, samplePdf(), "doc.pdf", "application/pdf"),
                400,
                "LOGO_INVALID_TYPE");

        // Upload: 413 LOGO_TOO_LARGE before 404 AUCTION_NOT_FOUND & 403 NOT_AUCTION_OWNER
        byte[] overLimit = validJpegOfExactSize(OVER_MAX_LOGO_BYTES);
        assertProblem(
                putLogo(b.accessToken(), missingAuction, 999_999L, overLimit, "big.jpg", "image/jpeg"),
                413,
                "LOGO_TOO_LARGE");
        assertProblem(
                putLogo(b.accessToken(), auctionId, t1, overLimit, "big.jpg", "image/jpeg"),
                413,
                "LOGO_TOO_LARGE");

        // Upload: 404 AUCTION_NOT_FOUND before 403 NOT_AUCTION_OWNER and before 404 TEAM_NOT_FOUND
        assertProblem(
                putLogo(b.accessToken(), missingAuction, "abc", validSmallJpeg(), "h.jpg", "image/jpeg"),
                404,
                "AUCTION_NOT_FOUND");
        assertProblem(
                putLogo(a.accessToken(), missingAuction, "abc", validSmallJpeg(), "h.jpg", "image/jpeg"),
                404,
                "AUCTION_NOT_FOUND");

        // Upload: 403 NOT_AUCTION_OWNER before 404 TEAM_NOT_FOUND (for both B and O1)
        assertProblem(
                putLogo(b.accessToken(), auctionId, 999_999_999L, validSmallJpeg(), "h.jpg", "image/jpeg"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putLogo(b.accessToken(), auctionId, "abc", validSmallJpeg(), "h.jpg", "image/jpeg"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putLogo(o1.accessToken(), auctionId, 999_999_999L, validSmallJpeg(), "h.jpg", "image/jpeg"),
                403,
                "NOT_AUCTION_OWNER");

        // Read: 401 (bad token) -> 404 AUCTION_NOT_FOUND -> 404 TEAM_NOT_FOUND -> 404 LOGO_NOT_FOUND
        assertProblem(
                given().header("Authorization", "Bearer abc.def.ghi").get(logoPath(missingAuction, "abc")),
                401,
                "UNAUTHENTICATED");
        assertProblem(getLogo(missingAuction, "abc"), 404, "AUCTION_NOT_FOUND");
        assertProblem(getLogo(auctionId, "abc"), 404, "TEAM_NOT_FOUND");
        assertProblem(getLogo(auctionId, t1), 404, "LOGO_NOT_FOUND");
    }
}
