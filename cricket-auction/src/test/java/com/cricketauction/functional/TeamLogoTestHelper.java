package com.cricketauction.functional;

import static com.cricketauction.functional.PlayerTestHelper.validPng;
import static com.cricketauction.functional.TeamTestHelper.teamPath;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * Shared HTTP-only helpers and media fixtures for FEAT-014 (Team logo) functional tests.
 * Owned by the functional-tester agent; never imports application classes.
 */
final class TeamLogoTestHelper {

    static final int EXACT_MAX_LOGO_BYTES = 5_242_880; // 5 MB
    static final int OVER_MAX_LOGO_BYTES = 5_242_881;
    static final int OVER_MULTIPART_LIMIT_BYTES = 10_485_761; // > 10 MB server multipart limit
    static final int SAMPLE_JPEG_BYTES = 102_400; // 100 KB (story fixture)
    static final int SAMPLE_PNG_BYTES = 51_200; // 50 KB (story fixture)

    private static final byte[] BASE_PNG = validPng();
    private static final int PNG_IEND_LENGTH = 12;

    /** Standard 1x1 lossless WebP (RIFF....WEBP + VP8L chunk). */
    private static final byte[] SAMPLE_WEBP = new byte[] {
        0x52, 0x49, 0x46, 0x46, // "RIFF"
        0x1A, 0x00, 0x00, 0x00, // file size - 8 = 26
        0x57, 0x45, 0x42, 0x50, // "WEBP"
        0x56, 0x50, 0x38, 0x4C, // "VP8L"
        0x0D, 0x00, 0x00, 0x00, // chunk size = 13
        0x2F, 0x00, 0x00, 0x00, 0x10, 0x07, 0x10, 0x11, 0x11, (byte) 0x88, (byte) 0x88, (byte) 0xFE, 0x07,
        0x00 // RIFF even-byte padding
    };

    private TeamLogoTestHelper() {}

    // ---------------------------------------------------------------- paths & HTTP wrappers

    static String logoPath(String auctionId, Object teamId) {
        return teamPath(auctionId, teamId) + "/logo";
    }

    static Response putLogo(
            String token, String auctionId, Object teamId, byte[] bytes, String fileName, String mimeType) {
        return given().auth().oauth2(token)
                .multiPart("file", fileName, bytes, mimeType)
                .put(logoPath(auctionId, teamId));
    }

    static Response getLogo(String auctionId, Object teamId) {
        return given().get(logoPath(auctionId, teamId));
    }

    static Response getLogo(String token, String auctionId, Object teamId) {
        return given().auth().oauth2(token).get(logoPath(auctionId, teamId));
    }

    static Response deleteLogo(String token, String auctionId, Object teamId) {
        return given().auth().oauth2(token).delete(logoPath(auctionId, teamId));
    }

    static void assertProblem(Response response, int status, String errorCode) {
        response.then()
                .statusCode(status)
                .contentType("application/problem+json")
                .body("errorCode", equalTo(errorCode))
                .body("requestId", notNullValue());
    }

    static void assertStoredLogo(String auctionId, long teamId, String expectedContentType, byte[] expectedBytes) {
        Response response = getLogo(auctionId, teamId);
        response.then().statusCode(200).contentType(expectedContentType);
        assertThat(response.asByteArray()).isEqualTo(expectedBytes);
    }

    // ---------------------------------------------------------------- media fixtures

    /**
     * Returns a genuinely decodable PNG of exact byte length {@code targetBytes} by inserting a valid
     * ancillary {@code tEXt} chunk (with valid CRC-32) immediately before the trailing {@code IEND} chunk.
     */
    static byte[] validPngOfExactSize(int targetBytes) {
        if (targetBytes == BASE_PNG.length) {
            return BASE_PNG.clone();
        }
        int needed = targetBytes - BASE_PNG.length;
        // 4-byte length + 4-byte type ("tEXt") + 4-byte keyword ("pad\0") + 4-byte CRC = 16 bytes min
        if (needed < 16) {
            throw new IllegalArgumentException(
                    "targetBytes must be >= " + (BASE_PNG.length + 16) + ", got " + targetBytes);
        }
        int dataLen = needed - 12;
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);
        byte[] data = new byte[dataLen];
        data[0] = 'p';
        data[1] = 'a';
        data[2] = 'd';
        data[3] = 0x00;
        Arrays.fill(data, 4, dataLen, (byte) 'a');

        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);

        ByteBuffer out = ByteBuffer.allocate(targetBytes);
        int beforeIend = BASE_PNG.length - PNG_IEND_LENGTH;
        out.put(BASE_PNG, 0, beforeIend);
        out.putInt(dataLen);
        out.put(type);
        out.put(data);
        out.putInt((int) crc.getValue());
        out.put(BASE_PNG, beforeIend, PNG_IEND_LENGTH);
        return out.array();
    }

    static byte[] validWebp() {
        return SAMPLE_WEBP.clone();
    }

    /** Truncated 2-byte JPEG start-of-image marker (missing the 3rd 0xFF byte required by BR-4). */
    static byte[] truncatedJpegMagic() {
        return new byte[] {(byte) 0xFF, (byte) 0xD8};
    }

    /** First 7 bytes of PNG signature (missing final 0x0A byte required by BR-4). */
    static byte[] truncatedPngMagic() {
        return new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A};
    }
}
