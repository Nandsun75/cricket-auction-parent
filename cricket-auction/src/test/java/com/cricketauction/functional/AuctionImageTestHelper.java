package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

/**
 * Shared HTTP-only helpers for FEAT-025 (Auction image) functional tests. Media fixtures come from
 * {@link TeamLogoTestHelper} and {@link PlayerTestHelper}. Owned by the functional-tester agent; never imports
 * application classes.
 */
final class AuctionImageTestHelper {

    static final int MAX_IMAGE_BYTES = 5_242_880; // 5 MB (BR-1)
    static final int OVER_MAX_IMAGE_BYTES = 5_242_881;
    static final int SIX_MB = 6 * 1024 * 1024; // AC-3
    static final int ONE_MB = 1024 * 1024; // AC-1

    private AuctionImageTestHelper() {}

    static String imagePath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/image";
    }

    /** {@code null} token sends no Authorization header. */
    private static RequestSpecification authed(String token) {
        return token == null ? given() : given().auth().oauth2(token);
    }

    static Response putImage(String token, String auctionId, byte[] bytes, String fileName, String mimeType) {
        return authed(token).multiPart("file", fileName, bytes, mimeType).put(imagePath(auctionId));
    }

    /** {@code null} token = anonymous. */
    static Response getImage(String token, String auctionId) {
        return authed(token).get(imagePath(auctionId));
    }

    static Response getImage(String auctionId) {
        return getImage(null, auctionId);
    }

    /** GET of an {@code imageUrl} exactly as the API returned it (relative path or absolute URL). */
    static Response getUrl(String imageUrl) {
        return given().get(imageUrl);
    }

    /** Uploads expecting 200 and returns the {@code imageUrl}. */
    static String upload(String token, String auctionId, byte[] bytes, String fileName, String mimeType) {
        Response r = putImage(token, auctionId, bytes, fileName, mimeType);
        assertThat(r.statusCode()).as("upload status: %s", r.asString()).isEqualTo(200);
        String url = r.path("imageUrl");
        assertThat(url).isNotBlank();
        return url;
    }

    /** The {@code imageUrl} of the public auction detail ({@code null} when none). */
    static String detailImageUrl(String auctionId) {
        return view(null, auctionId).path("imageUrl");
    }

    static Response view(String token, String auctionId) {
        Response r = authed(token).get(AUCTIONS + "/" + auctionId);
        assertThat(r.statusCode()).as("detail status: %s", r.asString()).isEqualTo(200);
        return r;
    }

    /** Asserts GET /auctions/{id}/image serves exactly these bytes with this content type. */
    static void assertServes(String auctionId, String contentType, byte[] bytes) {
        Response r = getImage(auctionId);
        assertThat(r.statusCode()).as("GET image status: %s", r.asString()).isEqualTo(200);
        assertThat(r.contentType()).startsWith(contentType);
        assertThat(r.asByteArray()).isEqualTo(bytes);
    }

    static void assertNoImage(String auctionId) {
        assertThat((Object) view(null, auctionId).path("imageUrl")).isNull();
        StartAuctionTestHelper.assertProblem(getImage(auctionId), 404, "IMAGE_NOT_FOUND");
    }
}
