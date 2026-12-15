package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.get;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.PlayerTestHelper.validGif;
import static com.cricketauction.functional.PlayerTestHelper.validJpegOfExactSize;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.TeamLogoTestHelper.EXACT_MAX_LOGO_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.OVER_MAX_LOGO_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.OVER_MULTIPART_LIMIT_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_JPEG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.assertProblem;
import static com.cricketauction.functional.TeamLogoTestHelper.assertStoredLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.deleteLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.getLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.logoPath;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.truncatedJpegMagic;
import static com.cricketauction.functional.TeamLogoTestHelper.truncatedPngMagic;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamLogoTestHelper.validWebp;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeam;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.extractId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-014 AC-1..AC-6, AC-9, AC-10 & AC-11: team logo upload, public read, replacement, magic-byte
 * content-type sniffing, 5 MB exact/over size boundaries, request shape and method checks, cleanup
 * on team and auction delete, multiple teams with independent logos, and preservation of team version
 * and accepted/rejected owner status.
 */
@Tag("FEAT-014")
class FEAT014TeamLogoFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1 (team without logo)

    @Test
    @Tag("AC-1")
    void teamWithoutLogoHasNullLogoUrlAcrossTeamResponsesAndGetLogoReturns404LogoNotFound() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);

        // Create response has logoUrl = null (BR-2)
        Response created = createTeam(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        created.then().body("$", hasKey("logoUrl")).body("logoUrl", nullValue());
        long t1 = extractId(created);

        // Public & authenticated single team GET -> logoUrl = null
        getTeam(auctionId, t1).then().statusCode(200).body("$", hasKey("logoUrl")).body("logoUrl", nullValue());
        getTeam(a.accessToken(), auctionId, t1).then().statusCode(200).body("logoUrl", nullValue());
        getTeam(b.accessToken(), auctionId, t1).then().statusCode(200).body("logoUrl", nullValue());
        getTeam(o1.accessToken(), auctionId, t1).then().statusCode(200).body("logoUrl", nullValue());

        // Public & authenticated team list -> logoUrl = null
        listTeams(auctionId).then().statusCode(200).body("[0].logoUrl", nullValue());
        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("[0].logoUrl", nullValue());

        // Rename team without logo -> still logoUrl = null (BR-2)
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Deccan Hawks", o1.phone(), 0))
                .then()
                .statusCode(200)
                .body("logoUrl", nullValue())
                .body("version", equalTo(1));

        // Public GET .../logo -> 404 LOGO_NOT_FOUND with X-Request-Id echoed
        Response missingPublic = given().header("X-Request-Id", "ft-feat014-missing-logo")
                .get(logoPath(auctionId, t1));
        missingPublic.then().header("X-Request-Id", equalTo("ft-feat014-missing-logo"));
        assertProblem(missingPublic, 404, "LOGO_NOT_FOUND");

        // Authenticated GET .../logo (A, B, O1) -> also 404 LOGO_NOT_FOUND
        assertProblem(getLogo(a.accessToken(), auctionId, t1), 404, "LOGO_NOT_FOUND");
        assertProblem(getLogo(b.accessToken(), auctionId, t1), 404, "LOGO_NOT_FOUND");
        assertProblem(getLogo(o1.accessToken(), auctionId, t1), 404, "LOGO_NOT_FOUND");
    }

    // ------------------------------------------------------------------ AC-2 (upload JPEG & public read)

    @Test
    @Tag("AC-2")
    void auctionOwnerUploads100KbJpegPreservesVersionAndAnyoneCanReadLogoAndTeamList() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Rename once so we verify logo upload preserves a non-zero version v = 1 as well
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad Hawks XI", o1.phone(), 0))
                .then()
                .statusCode(200)
                .body("version", equalTo(1));

        byte[] jpeg100Kb = validJpegOfExactSize(SAMPLE_JPEG_BYTES);
        assertThat(ImageIO.read(new ByteArrayInputStream(jpeg100Kb))).isNotNull();

        String expectedLogoUrl = "/api/v1/auctions/" + auctionId + "/teams/" + t1 + "/logo";

        Response uploaded = given().auth().oauth2(a.accessToken())
                .header("X-Request-Id", "ft-feat014-upload-jpeg")
                .multiPart("file", "hawks.jpg", jpeg100Kb, "image/jpeg")
                .put(logoPath(auctionId, t1));

        uploaded.then()
                .statusCode(200)
                .header("X-Request-Id", equalTo("ft-feat014-upload-jpeg"))
                .body("id", equalTo((int) t1))
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Hyderabad Hawks XI"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(o1.phoneMasked()))
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(1))
                .body("createdAt", endsWith("Z"))
                .body("updatedAt", endsWith("Z"));
        assertThat(Instant.parse(uploaded.path("createdAt"))).isNotNull();
        assertThat(Instant.parse(uploaded.path("updatedAt"))).isNotNull();
        assertThat(uploaded.asString()).doesNotContain(o1.phone());

        // GET on logoUrl without a token -> 200, image/jpeg, exact bytes
        Response publicLogo = given().get(expectedLogoUrl);
        publicLogo.then().statusCode(200).contentType("image/jpeg");
        assertThat(publicLogo.asByteArray()).isEqualTo(jpeg100Kb);

        // GET on logoUrl with valid tokens (A, B, O1) -> 200, image/jpeg, exact bytes
        for (TestUser viewer : new TestUser[] {a, b, o1}) {
            Response authedLogo = getLogo(viewer.accessToken(), auctionId, t1);
            authedLogo.then().statusCode(200).contentType("image/jpeg");
            assertThat(authedLogo.asByteArray()).isEqualTo(jpeg100Kb);
        }

        // Team list and single team GET show the same logoUrl and unchanged version
        listTeams(auctionId).then().statusCode(200).body("[0].logoUrl", equalTo(expectedLogoUrl));
        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("[0].logoUrl", equalTo(expectedLogoUrl));
        getTeam(auctionId, t1)
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(1));

        // Renaming the team afterwards preserves logoUrl in the rename response (BR-2)
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad Super Hawks", o1.phone(), 1))
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(2));
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg100Kb);
    }

    // ------------------------------------------------------------------ AC-3 (replace logo)

    @Test
    @Tag("AC-3")
    void uploadingPngReplacesExistingJpegWithoutChangingVersionAndServesPng() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        byte[] jpeg100Kb = validJpegOfExactSize(SAMPLE_JPEG_BYTES);
        byte[] png50Kb = validPngOfExactSize(SAMPLE_PNG_BYTES);
        assertThat(ImageIO.read(new ByteArrayInputStream(png50Kb))).isNotNull();

        String expectedLogoUrl = logoPath(auctionId, t1);

        putLogo(a.accessToken(), auctionId, t1, jpeg100Kb, "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(0));
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg100Kb);

        // Replace with 50 KB PNG -> 200, version unchanged (0), GET returns PNG bytes with image/png
        putLogo(a.accessToken(), auctionId, t1, png50Kb, "hawks.png", "image/png")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(0));
        assertStoredLogo(auctionId, t1, "image/png", png50Kb);

        // Replace back with a small JPEG -> 200, version still 0, GET returns new JPEG
        byte[] replacementJpeg = validSmallJpeg();
        putLogo(a.accessToken(), auctionId, t1, replacementJpeg, "hawks-v2.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(0));
        assertStoredLogo(auctionId, t1, "image/jpeg", replacementJpeg);
    }

    // ------------------------------------------------------------------ AC-4 (magic-byte sniffing)

    @Test
    @Tag("AC-4")
    void invalidFileTypesAndEmptyFileReturn400LogoInvalidTypeAndKeepExistingLogo() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Seed existing JPEG logo
        byte[] originalJpeg = validJpegOfExactSize(SAMPLE_JPEG_BYTES);
        putLogo(a.accessToken(), auctionId, t1, originalJpeg, "orig.jpg", "image/jpeg")
                .then()
                .statusCode(200);

        // 1. PDF
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, samplePdf(), "doc.pdf", "application/pdf"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 2. PDF named logo.png with declared image/png
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, samplePdf(), "logo.png", "image/png"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 3. PDF named logo.jpg with declared image/jpeg
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, samplePdf(), "logo.jpg", "image/jpeg"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 4. GIF
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, validGif(), "anim.gif", "image/gif"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 5. WebP
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, validWebp(), "logo.webp", "image/webp"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 6. Empty file (declared JPEG and declared PNG)
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, new byte[0], "empty.jpg", "image/jpeg"),
                400,
                "LOGO_INVALID_TYPE");
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, new byte[0], "empty.png", "image/png"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 7. Truncated magic bytes and plain text disguised as PNG
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, truncatedJpegMagic(), "short.jpg", "image/jpeg"),
                400,
                "LOGO_INVALID_TYPE");
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, truncatedPngMagic(), "short.png", "image/png"),
                400,
                "LOGO_INVALID_TYPE");
        assertProblem(
                putLogo(
                        a.accessToken(),
                        auctionId,
                        t1,
                        "not an image".getBytes(StandardCharsets.UTF_8),
                        "logo.png",
                        "image/png"),
                400,
                "LOGO_INVALID_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);
    }

    @Test
    @Tag("AC-4")
    void contentTypeIsDetectedBySignatureRegardlessOfFilenameOrDeclaredPartType() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Real PNG named logo.jpg with declared image/jpeg -> 200 and GET returns image/png
        byte[] png50Kb = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), auctionId, t1, png50Kb, "logo.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(logoPath(auctionId, t1)))
                .body("version", equalTo(0));
        assertStoredLogo(auctionId, t1, "image/png", png50Kb);

        // Real JPEG named logo.png with declared image/png -> 200 and GET returns image/jpeg
        byte[] jpeg = validSmallJpeg();
        putLogo(a.accessToken(), auctionId, t1, jpeg, "logo.png", "image/png")
                .then()
                .statusCode(200)
                .body("version", equalTo(0));
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);

        // Real JPEG named document.pdf with application/octet-stream -> 200 and GET returns image/jpeg
        putLogo(a.accessToken(), auctionId, t1, jpeg, "document.pdf", "application/octet-stream")
                .then()
                .statusCode(200);
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void failedUploadOnTeamWithoutLogoLeavesLogoUrlNullAndGet404() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, validWebp(), "logo.webp", "image/webp"),
                400,
                "LOGO_INVALID_TYPE");

        getTeam(auctionId, t1).then().statusCode(200).body("logoUrl", nullValue()).body("version", equalTo(0));
        assertProblem(getLogo(auctionId, t1), 404, "LOGO_NOT_FOUND");
    }

    // ------------------------------------------------------------------ AC-5 (size limits)

    @Test
    @Tag("AC-5")
    void logoOver5MbReturns413LogoTooLargeAndKeepsOldLogoWhileExact5MbReturns200() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Seed existing PNG logo
        byte[] originalPng = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), auctionId, t1, originalPng, "orig.png", "image/png")
                .then()
                .statusCode(200);

        // 5,242,881 bytes JPEG -> 413 LOGO_TOO_LARGE and old logo kept
        byte[] overLimitJpeg = validJpegOfExactSize(OVER_MAX_LOGO_BYTES);
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, overLimitJpeg, "too-big.jpg", "image/jpeg"),
                413,
                "LOGO_TOO_LARGE");
        assertStoredLogo(auctionId, t1, "image/png", originalPng);
        getTeam(auctionId, t1).then().statusCode(200).body("version", equalTo(0));

        // 5,242,881 bytes PNG -> 413 LOGO_TOO_LARGE and old logo kept
        byte[] overLimitPng = validPngOfExactSize(OVER_MAX_LOGO_BYTES);
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, overLimitPng, "too-big.png", "image/png"),
                413,
                "LOGO_TOO_LARGE");
        assertStoredLogo(auctionId, t1, "image/png", originalPng);

        // Exactly 5,242,880 bytes JPEG -> 200 and GET returns all 5,242,880 bytes
        byte[] exactLimitJpeg = validJpegOfExactSize(EXACT_MAX_LOGO_BYTES);
        putLogo(a.accessToken(), auctionId, t1, exactLimitJpeg, "exact-5mb.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(logoPath(auctionId, t1)))
                .body("version", equalTo(0));
        assertStoredLogo(auctionId, t1, "image/jpeg", exactLimitJpeg);
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void payloadExceeding10MbServerMultipartLimitReturns413LogoTooLarge() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        byte[] over10Mb = validJpegOfExactSize(OVER_MULTIPART_LIMIT_BYTES);
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, over10Mb, "huge.jpg", "image/jpeg"),
                413,
                "LOGO_TOO_LARGE");
        assertProblem(getLogo(auctionId, t1), 404, "LOGO_NOT_FOUND");
    }

    // ------------------------------------------------------------------ AC-6 (request shape & methods)

    @Test
    @Tag("AC-6")
    void missingFilePartNonMultipartContentTypesAndDeleteMethodAreRejectedWithoutChangingLogo() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        byte[] originalJpeg = validSmallJpeg();
        putLogo(a.accessToken(), auctionId, t1, originalJpeg, "orig.jpg", "image/jpeg")
                .then()
                .statusCode(200);

        // 1. Multipart without "file" part -> 400 VALIDATION_FAILED naming field "file"
        given().auth().oauth2(a.accessToken())
                .multiPart("logo", "hawks.jpg", originalJpeg, "image/jpeg")
                .put(logoPath(auctionId, t1))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("file"));
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 2. JSON body -> 415 UNSUPPORTED_MEDIA_TYPE
        Response jsonResp = given().auth().oauth2(a.accessToken())
                .contentType(ContentType.JSON)
                .body("{\"file\":\"abc\"}")
                .put(logoPath(auctionId, t1));
        assertProblem(jsonResp, 415, "UNSUPPORTED_MEDIA_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 3. Plain text body -> 415 UNSUPPORTED_MEDIA_TYPE
        Response textResp = given().auth().oauth2(a.accessToken())
                .contentType("text/plain")
                .body("not multipart".getBytes(StandardCharsets.UTF_8))
                .put(logoPath(auctionId, t1));
        assertProblem(textResp, 415, "UNSUPPORTED_MEDIA_TYPE");
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 4. Missing Content-Type header -> 415 UNSUPPORTED_MEDIA_TYPE
        HttpRequest noCtReq = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + logoPath(auctionId, t1)))
                .header("Authorization", "Bearer " + a.accessToken())
                .PUT(HttpRequest.BodyPublishers.ofString("raw", StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> noCtResp =
                HttpClient.newHttpClient().send(noCtReq, HttpResponse.BodyHandlers.ofString());
        assertThat(noCtResp.statusCode()).isEqualTo(415);
        assertThat(new Claims(noCtResp.body()).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(new Claims(noCtResp.body()).str("requestId")).isNotBlank();
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 5. DELETE .../logo -> 405 (no remove-logo endpoint, BR-5) and existing logo remains
        deleteLogo(a.accessToken(), auctionId, t1).then().statusCode(405);
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);

        // 6. POST .../logo -> 405 (only PUT and GET are defined)
        given().auth().oauth2(a.accessToken())
                .multiPart("file", "hawks.jpg", originalJpeg, "image/jpeg")
                .post(logoPath(auctionId, t1))
                .then()
                .statusCode(405);
        assertStoredLogo(auctionId, t1, "image/jpeg", originalJpeg);
    }

    // ------------------------------------------------------------------ AC-9 (removed with team & auction)

    @Test
    @Tag("AC-9")
    void deletingTeamRemovesItsLogoWhileKeepingSiblingAndDeletingAuctionRemovesRemainingLogos() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", "Reddy");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Chennai Chargers", o2.phone());

        byte[] jpeg = validJpegOfExactSize(SAMPLE_JPEG_BYTES);
        byte[] png = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), auctionId, t1, jpeg, "t1.jpg", "image/jpeg").then().statusCode(200);
        putLogo(a.accessToken(), auctionId, t2, png, "t2.png", "image/png").then().statusCode(200);

        String t1LogoUrl = logoPath(auctionId, t1);
        String t2LogoUrl = logoPath(auctionId, t2);
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);
        assertStoredLogo(auctionId, t2, "image/png", png);

        // Delete T1 -> T1's logo returns 404 TEAM_NOT_FOUND, T2's logo still returns 200
        deleteTeam(a.accessToken(), auctionId, t1).then().statusCode(204);
        assertProblem(given().get(t1LogoUrl), 404, "TEAM_NOT_FOUND");
        Response t2StillThere = given().get(t2LogoUrl);
        t2StillThere.then().statusCode(200).contentType("image/png");
        assertThat(t2StillThere.asByteArray()).isEqualTo(png);

        // Delete auction -> T2's (and T1's) former logo URLs return 404 AUCTION_NOT_FOUND
        deleteAuction(a.accessToken(), auctionId).then().statusCode(204);
        assertProblem(given().get(t2LogoUrl), 404, "AUCTION_NOT_FOUND");
        assertProblem(given().get(t1LogoUrl), 404, "AUCTION_NOT_FOUND");
    }

    // ------------------------------------------------------------------ AC-10 (two teams, two logos)

    @Test
    @Tag("AC-10")
    void twoTeamsInSameAuctionStoreAndServeTheirOwnIndependentLogos() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", "Reddy");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Chennai Chargers", o2.phone());

        byte[] jpeg = validJpegOfExactSize(SAMPLE_JPEG_BYTES);
        byte[] png = validPngOfExactSize(SAMPLE_PNG_BYTES);

        String t1LogoUrl = logoPath(auctionId, t1);
        String t2LogoUrl = logoPath(auctionId, t2);

        putLogo(a.accessToken(), auctionId, t1, jpeg, "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(t1LogoUrl));
        putLogo(a.accessToken(), auctionId, t2, png, "chargers.png", "image/png")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(t2LogoUrl));

        // Each logoUrl serves its own bytes and content type
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);
        assertStoredLogo(auctionId, t2, "image/png", png);

        // Team list exposes each team's own logoUrl
        Response listed = listTeams(auctionId);
        listed.then().statusCode(200);
        List<Map<String, Object>> teams = listed.path("$");
        assertThat(teams).hasSize(2);
        assertThat(teams.stream()
                        .filter(m -> ((Number) m.get("id")).longValue() == t1)
                        .findFirst()
                        .orElseThrow()
                        .get("logoUrl"))
                .isEqualTo(t1LogoUrl);
        assertThat(teams.stream()
                        .filter(m -> ((Number) m.get("id")).longValue() == t2)
                        .findFirst()
                        .orElseThrow()
                        .get("logoUrl"))
                .isEqualTo(t2LogoUrl);

        // Replacing T1's logo leaves T2's logo untouched
        byte[] smallJpeg = validSmallJpeg();
        putLogo(a.accessToken(), auctionId, t1, smallJpeg, "hawks2.jpg", "image/jpeg")
                .then()
                .statusCode(200);
        assertStoredLogo(auctionId, t1, "image/jpeg", smallJpeg);
        assertStoredLogo(auctionId, t2, "image/png", png);
    }

    // ------------------------------------------------------------------ AC-11 (no version or owner change)

    @Test
    @Tag("AC-11")
    void uploadingAndReplacingLogoOnAcceptedTeamPreservesVersionAndAcceptedOwnerStatus() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createAuction(a, 4, 5);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // O1 accepts via FEAT-017 -> status ACCEPTED, capture version v
        Response accepted = accept(o1.accessToken(), auctionId, t1);
        accepted.then().statusCode(200).body("owner.status", equalTo("ACCEPTED"));
        int versionAfterAccept = ((Number) accepted.path("version")).intValue();

        byte[] jpeg = validJpegOfExactSize(SAMPLE_JPEG_BYTES);
        byte[] png = validPngOfExactSize(SAMPLE_PNG_BYTES);
        String expectedLogoUrl = logoPath(auctionId, t1);

        // Upload JPEG -> 200, version unchanged, owner.status stays ACCEPTED
        putLogo(a.accessToken(), auctionId, t1, jpeg, "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(versionAfterAccept))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("ACCEPTED"))
                .body("owner.phoneMasked", equalTo(o1.phoneMasked()));

        // Replace with PNG -> 200, version still unchanged, owner.status still ACCEPTED
        putLogo(a.accessToken(), auctionId, t1, png, "hawks.png", "image/png")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(versionAfterAccept))
                .body("owner.status", equalTo("ACCEPTED"));

        // GET team and auction startReadiness confirm no new acceptance needed
        getTeam(auctionId, t1)
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(expectedLogoUrl))
                .body("version", equalTo(versionAfterAccept))
                .body("owner.status", equalTo("ACCEPTED"));
        get(null, auctionId)
                .then()
                .statusCode(200)
                .body("startReadiness.ownersAccepted", equalTo(1))
                .body("startReadiness.ownersPending", equalTo(0));
    }

    @Test
    @Tag("AC-11")
    @Tag("EDGE")
    void uploadingLogoOnRejectedTeamPreservesVersionAndRejectedOwnerStatus() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createAuction(a, 4, 5);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        Response rejected = reject(o1.accessToken(), auctionId, t1);
        rejected.then().statusCode(200).body("owner.status", equalTo("REJECTED"));
        int versionAfterReject = ((Number) rejected.path("version")).intValue();

        putLogo(a.accessToken(), auctionId, t1, validSmallJpeg(), "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("logoUrl", equalTo(logoPath(auctionId, t1)))
                .body("version", equalTo(versionAfterReject))
                .body("owner.status", equalTo("REJECTED"));
    }
}
