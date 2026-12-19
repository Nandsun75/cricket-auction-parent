package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionImageTestHelper.MAX_IMAGE_BYTES;
import static com.cricketauction.functional.AuctionImageTestHelper.OVER_MAX_IMAGE_BYTES;
import static com.cricketauction.functional.AuctionImageTestHelper.SIX_MB;
import static com.cricketauction.functional.AuctionImageTestHelper.assertNoImage;
import static com.cricketauction.functional.AuctionImageTestHelper.assertServes;
import static com.cricketauction.functional.AuctionImageTestHelper.detailImageUrl;
import static com.cricketauction.functional.AuctionImageTestHelper.imagePath;
import static com.cricketauction.functional.AuctionImageTestHelper.putImage;
import static com.cricketauction.functional.AuctionImageTestHelper.upload;
import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.PlayerTestHelper.validGif;
import static com.cricketauction.functional.PlayerTestHelper.validJpegOfExactSize;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.TeamLogoTestHelper.OVER_MULTIPART_LIMIT_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.truncatedJpegMagic;
import static com.cricketauction.functional.TeamLogoTestHelper.truncatedPngMagic;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-025 AC-3 and AC-4 (+ BR-1): the 5 MB limit (exactly 5,242,880 bytes accepted, one byte more refused with 413
 * IMAGE_TOO_LARGE), content sniffing (415 IMAGE_INVALID_TYPE for a PDF or text renamed .png, GIF, truncated
 * signatures and an empty file), a refused upload never changes the stored image, and the request shape (missing
 * file part, wrong content type, other methods).
 */
@Tag("FEAT-025")
class FEAT025ValidationFT extends FunctionalTestBase {

    private static String draftAuction(TestUser a) {
        return OwnerInvitationTestHelper.createAuction(a, 2, 2);
    }

    // ------------------------------------------------------------------ AC-3 size

    @Test
    @Tag("AC-3")
    void sixMbFileIsRefusedWith413ImageTooLargeAndNothingIsStored() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);

        assertProblem(
                putImage(a.accessToken(), id, validPngOfExactSize(SIX_MB), "big.png", "image/png"),
                413,
                "IMAGE_TOO_LARGE");

        assertNoImage(id);
    }

    @Test
    @Tag("AC-3")
    void sixMbJpegIsRefusedAndTheExistingImageIsKept() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] original = validPngOfExactSize(40_000);
        String url = upload(a.accessToken(), id, original, "ok.png", "image/png");

        assertProblem(
                putImage(a.accessToken(), id, validJpegOfExactSize(SIX_MB), "big.jpg", "image/jpeg"),
                413,
                "IMAGE_TOO_LARGE");

        assertThat(detailImageUrl(id)).isEqualTo(url);
        assertServes(id, "image/png", original);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-1")
    void exactly5242880BytesIsAcceptedForPngAndJpeg() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String pngAuction = draftAuction(a);
        String jpegAuction = draftAuction(a);
        byte[] png = validPngOfExactSize(MAX_IMAGE_BYTES);
        byte[] jpeg = validJpegOfExactSize(MAX_IMAGE_BYTES);
        assertThat(png).hasSize(5_242_880);
        assertThat(jpeg).hasSize(5_242_880);

        upload(a.accessToken(), pngAuction, png, "max.png", "image/png");
        upload(a.accessToken(), jpegAuction, jpeg, "max.jpg", "image/jpeg");

        assertServes(pngAuction, "image/png", png);
        assertServes(jpegAuction, "image/jpeg", jpeg);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-1")
    void oneByteOver5MbIsRefusedWith413AndTheExistingImageIsKept() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] original = validSmallJpeg();
        String url = upload(a.accessToken(), id, original, "ok.jpg", "image/jpeg");

        assertProblem(
                putImage(a.accessToken(), id, validPngOfExactSize(OVER_MAX_IMAGE_BYTES), "over.png", "image/png"),
                413,
                "IMAGE_TOO_LARGE");
        assertProblem(
                putImage(a.accessToken(), id, validJpegOfExactSize(OVER_MAX_IMAGE_BYTES), "over.jpg", "image/jpeg"),
                413,
                "IMAGE_TOO_LARGE");

        assertThat(detailImageUrl(id)).isEqualTo(url);
        assertServes(id, "image/jpeg", original);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void payloadAboveTheServerMultipartLimitIsAlso413ImageTooLarge() {
        // same behaviour as team logos (BR-1): a request above the 10 MB multipart limit is a 413 with the image code
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);

        assertProblem(
                putImage(
                        a.accessToken(),
                        id,
                        validJpegOfExactSize(OVER_MULTIPART_LIMIT_BYTES),
                        "huge.jpg",
                        "image/jpeg"),
                413,
                "IMAGE_TOO_LARGE");

        assertNoImage(id);
    }

    // ------------------------------------------------------------------ AC-4 content sniffing

    @Test
    @Tag("AC-4")
    void pdfRenamedToPngIsRefusedWith415ImageInvalidType() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);

        assertProblem(
                putImage(a.accessToken(), id, samplePdf(), "logo.png", "image/png"), 415, "IMAGE_INVALID_TYPE");

        assertNoImage(id);
    }

    @Test
    @Tag("AC-4")
    void refusedFilesNeverReplaceTheExistingImage() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] original = validPngOfExactSize(40_000);
        String url = upload(a.accessToken(), id, original, "ok.png", "image/png");

        // PDF under every image name / declared type
        assertProblem(putImage(a.accessToken(), id, samplePdf(), "a.pdf", "application/pdf"), 415, "IMAGE_INVALID_TYPE");
        assertProblem(putImage(a.accessToken(), id, samplePdf(), "a.png", "image/png"), 415, "IMAGE_INVALID_TYPE");
        assertProblem(putImage(a.accessToken(), id, samplePdf(), "a.jpg", "image/jpeg"), 415, "IMAGE_INVALID_TYPE");
        assertProblem(putImage(a.accessToken(), id, samplePdf(), "a.webp", "image/webp"), 415, "IMAGE_INVALID_TYPE");
        // text renamed .png
        assertProblem(
                putImage(
                        a.accessToken(),
                        id,
                        "not an image".getBytes(StandardCharsets.UTF_8),
                        "a.png",
                        "image/png"),
                415,
                "IMAGE_INVALID_TYPE");
        // GIF is not an allowed type
        assertProblem(putImage(a.accessToken(), id, validGif(), "a.gif", "image/gif"), 415, "IMAGE_INVALID_TYPE");

        assertThat(detailImageUrl(id)).isEqualTo(url);
        assertServes(id, "image/png", original);
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void emptyFileAndTruncatedSignaturesAreRefusedWith415() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);

        assertProblem(putImage(a.accessToken(), id, new byte[0], "e.png", "image/png"), 415, "IMAGE_INVALID_TYPE");
        assertProblem(putImage(a.accessToken(), id, new byte[0], "e.jpg", "image/jpeg"), 415, "IMAGE_INVALID_TYPE");
        assertProblem(
                putImage(a.accessToken(), id, truncatedPngMagic(), "t.png", "image/png"), 415, "IMAGE_INVALID_TYPE");
        assertProblem(
                putImage(a.accessToken(), id, truncatedJpegMagic(), "t.jpg", "image/jpeg"),
                415,
                "IMAGE_INVALID_TYPE");
        assertProblem(
                putImage(a.accessToken(), id, "RIFF".getBytes(StandardCharsets.US_ASCII), "t.webp", "image/webp"),
                415,
                "IMAGE_INVALID_TYPE");

        assertNoImage(id);
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void anInvalidReplacementOnAFreshAuctionLeavesImageUrlNull() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);

        putImage(a.accessToken(), id, samplePdf(), "logo.png", "image/png").then().statusCode(415);

        assertThat((Object) detailImageUrl(id)).isNull();
    }

    // ------------------------------------------------------------------ EDGE request shape

    @Test
    @Tag("EDGE")
    void missingFilePartIsAValidationError() {
        // BR-1: same as team logos, where a multipart request without the "file" part is 400 VALIDATION_FAILED
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] original = validSmallJpeg();
        upload(a.accessToken(), id, original, "ok.jpg", "image/jpeg");

        given().auth().oauth2(a.accessToken())
                .multiPart("image", "x.png", validPngOfExactSize(30_000), "image/png")
                .put(imagePath(id))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("file"));

        assertServes(id, "image/jpeg", original);
    }

    @Test
    @Tag("EDGE")
    void nonMultipartBodiesAreRefusedWith415UnsupportedMediaType() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);

        Response json = given().auth().oauth2(a.accessToken())
                .contentType(ContentType.JSON)
                .body("{\"file\":\"abc\"}")
                .put(imagePath(id));
        assertProblem(json, 415, "UNSUPPORTED_MEDIA_TYPE");

        Response text = given().auth().oauth2(a.accessToken())
                .contentType("text/plain")
                .body("not multipart".getBytes(StandardCharsets.UTF_8))
                .put(imagePath(id));
        assertProblem(text, 415, "UNSUPPORTED_MEDIA_TYPE");

        Response raw = given().auth().oauth2(a.accessToken())
                .contentType("image/png")
                .body(validPngOfExactSize(30_000))
                .put(imagePath(id));
        assertProblem(raw, 415, "UNSUPPORTED_MEDIA_TYPE");

        assertNoImage(id);
    }

    @Test
    @Tag("EDGE")
    void onlyPutAndGetAreDefinedOnTheImagePath() {
        // BR-1 / open question: the image is replaced, never deleted, so there is no DELETE
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] original = validSmallJpeg();
        upload(a.accessToken(), id, original, "ok.jpg", "image/jpeg");

        given().auth().oauth2(a.accessToken()).delete(imagePath(id)).then().statusCode(405);
        given().auth().oauth2(a.accessToken())
                .multiPart("file", "x.jpg", original, "image/jpeg")
                .post(imagePath(id))
                .then()
                .statusCode(405);

        assertServes(id, "image/jpeg", original);
    }
}
