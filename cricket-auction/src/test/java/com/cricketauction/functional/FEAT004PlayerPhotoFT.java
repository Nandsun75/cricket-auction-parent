package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.EXACT_MAX_PHOTO_BYTES;
import static com.cricketauction.functional.PlayerTestHelper.OVER_MAX_PHOTO_BYTES;
import static com.cricketauction.functional.PlayerTestHelper.OVER_MULTIPART_LIMIT_BYTES;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.getPhoto;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.photoPath;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.PlayerTestHelper.validGif;
import static com.cricketauction.functional.PlayerTestHelper.validJpegOfExactSize;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.validPng;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-004 AC-11, AC-12 & AC-13: player photo upload, replacement, content-type sniffing,
 * exact 5 MB boundary, >10 MB multipart limit, invalid file types, missing part, 415,
 * missing photo 404, and 405 on DELETE photo.
 */
@Tag("FEAT-004")
class FEAT004PlayerPhotoFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-11 (upload & replace)

    @Test
    @Tag("AC-11")
    void ownerUploads100KbJpegThenReplacesWithPngWithoutIncrementingVersion() throws Exception {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        byte[] jpeg100Kb = validJpegOfExactSize(102_400);
        // Sanity check that our fixture is genuinely decodable as an image
        assertThat(ImageIO.read(new ByteArrayInputStream(jpeg100Kb))).isNotNull();

        String expectedPhotoUrl = "/api/v1/auctions/" + auctionId + "/players/" + playerId + "/photo";

        putPhoto(token, auctionId, playerId, jpeg100Kb, "rohit.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("id", equalTo((int) playerId))
                .body("photoUrl", equalTo(expectedPhotoUrl))
                .body("phone", equalTo("9876543210"))
                .body("version", equalTo(0));

        Response fetchedJpeg = given().get(expectedPhotoUrl);
        fetchedJpeg.then().statusCode(200).contentType("image/jpeg");
        assertThat(fetchedJpeg.asByteArray()).isEqualTo(jpeg100Kb);

        // Replace with PNG -> version still unchanged (0) and GET serves PNG
        byte[] png = validPng();
        putPhoto(token, auctionId, playerId, png, "rohit.png", "image/png")
                .then()
                .statusCode(200)
                .body("photoUrl", equalTo(expectedPhotoUrl))
                .body("version", equalTo(0));

        Response fetchedPng = given().get(expectedPhotoUrl);
        fetchedPng.then().statusCode(200).contentType("image/png");
        assertThat(fetchedPng.asByteArray()).isEqualTo(png);

        getPlayer(token, auctionId, playerId)
                .then()
                .statusCode(200)
                .body("photoUrl", equalTo(expectedPhotoUrl))
                .body("version", equalTo(0));
    }

    @Test
    @Tag("AC-11")
    @Tag("EDGE")
    void photoContentTypeIsDetectedByFileSignatureRegardlessOfFilenameOrDeclaredMimeType() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        // Real JPEG disguised as .pdf with application/octet-stream -> accepted as image/jpeg
        byte[] jpeg = validSmallJpeg();
        putPhoto(token, auctionId, playerId, jpeg, "document.pdf", "application/octet-stream")
                .then()
                .statusCode(200);
        Response fetchedJpeg = getPhoto(auctionId, playerId);
        fetchedJpeg.then().statusCode(200).contentType("image/jpeg");
        assertThat(fetchedJpeg.asByteArray()).isEqualTo(jpeg);

        // Real PNG disguised as .jpg with image/jpeg -> accepted as image/png
        byte[] png = validPng();
        putPhoto(token, auctionId, playerId, png, "picture.jpg", "image/jpeg")
                .then()
                .statusCode(200);
        Response fetchedPng = getPhoto(auctionId, playerId);
        fetchedPng.then().statusCode(200).contentType("image/png");
        assertThat(fetchedPng.asByteArray()).isEqualTo(png);
    }

    // ------------------------------------------------------------------ AC-12 (photo validation & size bounds)

    @Test
    @Tag("AC-12")
    void invalidTypesOversizedFilesMissingPartAndNonMultipartAreRejectedAndKeepExistingPhoto() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        // Seed existing JPEG photo
        byte[] originalJpeg = validSmallJpeg();
        putPhoto(token, auctionId, playerId, originalJpeg, "orig.jpg", "image/jpeg").then().statusCode(200);

        // 1. PDF
        putPhoto(token, auctionId, playerId, samplePdf(), "doc.pdf", "application/pdf")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_INVALID_TYPE"))
                .body("requestId", notNullValue());
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 2. PDF renamed photo.jpg with declared image/jpeg
        putPhoto(token, auctionId, playerId, samplePdf(), "photo.jpg", "image/jpeg")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_INVALID_TYPE"));
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 3. GIF
        putPhoto(token, auctionId, playerId, validGif(), "anim.gif", "image/gif")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_INVALID_TYPE"));
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 4. Empty file
        putPhoto(token, auctionId, playerId, new byte[0], "empty.jpg", "image/jpeg")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_INVALID_TYPE"));
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 5. JPEG of 5,242,881 bytes (1 byte over 5 MB) -> 413 PHOTO_TOO_LARGE
        byte[] overLimit = validJpegOfExactSize(OVER_MAX_PHOTO_BYTES);
        putPhoto(token, auctionId, playerId, overLimit, "too-big.jpg", "image/jpeg")
                .then()
                .statusCode(413)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_TOO_LARGE"))
                .body("requestId", notNullValue());
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 6. Multipart with no "file" part -> 400 VALIDATION_FAILED naming file
        given().auth().oauth2(token)
                .multiPart("other", "photo.jpg", originalJpeg, "image/jpeg")
                .put(photoPath(auctionId, playerId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("file"));
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 7. JSON body -> 415 UNSUPPORTED_MEDIA_TYPE
        given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body("{\"file\":\"abc\"}")
                .put(photoPath(auctionId, playerId))
                .then()
                .statusCode(415)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 8. Plain text body -> 415 UNSUPPORTED_MEDIA_TYPE
        given().auth().oauth2(token)
                .contentType("text/plain")
                .body("not multipart".getBytes(StandardCharsets.UTF_8))
                .put(photoPath(auctionId, playerId))
                .then()
                .statusCode(415)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));
        assertStoredPhotoUnchanged(auctionId, playerId, originalJpeg);

        // 9. Exact 5,242,880-byte JPEG -> 200 and GET returns all 5,242,880 bytes
        byte[] exactLimit = validJpegOfExactSize(EXACT_MAX_PHOTO_BYTES);
        putPhoto(token, auctionId, playerId, exactLimit, "exact-5mb.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("version", equalTo(0));
        Response fetchedExact = getPhoto(auctionId, playerId);
        fetchedExact.then().statusCode(200).contentType("image/jpeg");
        assertThat(fetchedExact.asByteArray()).isEqualTo(exactLimit);
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void payloadExceeding10MbMultipartLimitReturns413PhotoTooLargeRfc7807() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        byte[] over10Mb = validJpegOfExactSize(OVER_MULTIPART_LIMIT_BYTES);
        putPhoto(token, auctionId, playerId, over10Mb, "huge.jpg", "image/jpeg")
                .then()
                .statusCode(413)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_TOO_LARGE"))
                .body("requestId", notNullValue());

        getPhoto(auctionId, playerId).then().statusCode(404).body("errorCode", equalTo("PHOTO_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ AC-13 (no photo & no DELETE endpoint)

    @Test
    @Tag("AC-13")
    void getPhotoWithoutPhotoReturns404PhotoNotFoundAndDeletePhotoReturns405() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        getPhoto(auctionId, playerId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHOTO_NOT_FOUND"))
                .body("requestId", notNullValue());

        given().auth().oauth2(token)
                .delete(photoPath(auctionId, playerId))
                .then()
                .statusCode(405);
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void photoEndpointsRejectUnknownCrossAuctionAndMalformedPlayerIdsWith404PlayerNotFound() {
        String token = registerAuctioneer();
        String auctionA = createAuctionId(token, validCreateBody());
        String auctionB = createAuctionId(token, validCreateBody());
        long otherPlayer = createPlayerId(token, auctionB, validPlayerBody());

        for (Object badId : List.of(999_999_999L, otherPlayer, "abc", 0, -1)) {
            getPhoto(auctionA, badId)
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("PLAYER_NOT_FOUND"));

            putPhoto(token, auctionA, badId, validSmallJpeg(), "p.jpg", "image/jpeg")
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("PLAYER_NOT_FOUND"));
        }
    }

    private static void assertStoredPhotoUnchanged(String auctionId, long playerId, byte[] expectedJpeg) {
        Response resp = getPhoto(auctionId, playerId);
        resp.then().statusCode(200).contentType("image/jpeg");
        assertThat(resp.asByteArray()).isEqualTo(expectedJpeg);
    }
}
