package com.cricketauction.functional;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Shared HTTP-only helpers, payload builders, and media fixtures for FEAT-004 (Players + photo)
 * functional tests. Owned by the functional-tester agent; never imports application classes.
 */
final class PlayerTestHelper {

    static final int EXACT_MAX_PHOTO_BYTES = 5_242_880; // 5 MB
    static final int OVER_MAX_PHOTO_BYTES = 5_242_881;
    static final int OVER_MULTIPART_LIMIT_BYTES = 10_485_761; // > 10 MB
    static final String MIN_BID_MESSAGE_1000 = "must be at least the auction's min bid (1,000)";
    static final String BUDGET_MESSAGE_100000 = "must not exceed the team budget (100,000)";

    private static final byte[] BASE_JPEG = generateBaseImage("jpg");
    private static final byte[] SAMPLE_PNG = generateBaseImage("png");
    private static final byte[] SAMPLE_GIF = generateBaseImage("gif");
    private static final byte[] SAMPLE_PDF =
            ("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);

    private PlayerTestHelper() {}

    // ---------------------------------------------------------------- paths

    static String playersPath(String auctionId) {
        return AuctionTestHelper.AUCTIONS + "/" + auctionId + "/players";
    }

    static String playerPath(String auctionId, Object playerId) {
        return playersPath(auctionId) + "/" + playerId;
    }

    static String photoPath(String auctionId, Object playerId) {
        return playerPath(auctionId, playerId) + "/photo";
    }

    // ---------------------------------------------------------------- payload builders

    /** The story's "Valid player" fixture. Mutable map so tests can override individual fields. */
    static Map<String, Object> validPlayerBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", "Rohit");
        body.put("lastName", "Sharma");
        body.put("role", "BATSMAN");
        body.put("phone", "9876543210");
        body.put("basePrice", 2_000L);
        return body;
    }

    /** Valid player without a phone (safe for adding multiple players in one auction without 409). */
    static Map<String, Object> validPlayerWithoutPhone(String firstName, String lastName, String role, Long basePrice) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", firstName);
        if (lastName != null) {
            body.put("lastName", lastName);
        }
        body.put("role", role);
        if (basePrice != null) {
            body.put("basePrice", basePrice);
        }
        return body;
    }

    /** Minimal valid create body: only required firstName and role. */
    static Map<String, Object> minimalPlayerBody(String firstName, String role) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", firstName);
        body.put("role", role);
        return body;
    }

    /** Builds a PUT body from a base map plus the required version. */
    static Map<String, Object> editPlayerBody(Map<String, Object> base, Object version) {
        Map<String, Object> body = new LinkedHashMap<>(base);
        body.put("version", version);
        return body;
    }

    // ---------------------------------------------------------------- HTTP wrappers

    static Response postPlayer(String token, String auctionId, Object body) {
        return given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(body)
                .post(playersPath(auctionId));
    }

    static Response createPlayer(String token, String auctionId, Map<String, Object> body) {
        Response response = postPlayer(token, auctionId, body);
        response.then().statusCode(201);
        return response;
    }

    static long createPlayerId(String token, String auctionId, Map<String, Object> body) {
        Number id = createPlayer(token, auctionId, body).path("id");
        return id.longValue();
    }

    static Response listPlayers(String auctionId) {
        return given().get(playersPath(auctionId));
    }

    static Response listPlayers(String token, String auctionId) {
        return given().auth().oauth2(token).get(playersPath(auctionId));
    }

    static Response getPlayer(String auctionId, Object playerId) {
        return given().get(playerPath(auctionId, playerId));
    }

    static Response getPlayer(String token, String auctionId, Object playerId) {
        return given().auth().oauth2(token).get(playerPath(auctionId, playerId));
    }

    static Response putPlayer(String token, String auctionId, Object playerId, Object body) {
        return given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(body)
                .put(playerPath(auctionId, playerId));
    }

    static Response deletePlayer(String token, String auctionId, Object playerId) {
        return given().auth().oauth2(token).delete(playerPath(auctionId, playerId));
    }

    static Response putPhoto(
            String token, String auctionId, Object playerId, byte[] bytes, String fileName, String mimeType) {
        return given().auth().oauth2(token)
                .multiPart("file", fileName, bytes, mimeType)
                .put(photoPath(auctionId, playerId));
    }

    static Response getPhoto(String auctionId, Object playerId) {
        return given().get(photoPath(auctionId, playerId));
    }

    static Response getPhoto(String token, String auctionId, Object playerId) {
        return given().auth().oauth2(token).get(photoPath(auctionId, playerId));
    }

    // ---------------------------------------------------------------- media fixtures

    /**
     * Returns a genuinely decodable JFIF JPEG of exact byte length {@code targetBytes} by inserting
     * standard JPEG COM (0xFF 0xFE) comment segments immediately after the APP0 JFIF header.
     */
    static byte[] validJpegOfExactSize(int targetBytes) {
        if (targetBytes == BASE_JPEG.length) {
            return BASE_JPEG.clone();
        }
        if (targetBytes < BASE_JPEG.length + 4) {
            throw new IllegalArgumentException(
                    "targetBytes must be >= " + (BASE_JPEG.length + 4) + ", got " + targetBytes);
        }
        int insertPos = 2;
        if (BASE_JPEG.length >= 6 && BASE_JPEG[2] == (byte) 0xFF && BASE_JPEG[3] == (byte) 0xE0) {
            int app0Len = ((BASE_JPEG[4] & 0xFF) << 8) | (BASE_JPEG[5] & 0xFF);
            insertPos = 4 + app0Len;
        }
        byte[] result = new byte[targetBytes];
        System.arraycopy(BASE_JPEG, 0, result, 0, insertPos);

        int pos = insertPos;
        int needed = targetBytes - BASE_JPEG.length;
        while (needed > 0) {
            int segSize;
            if (needed <= 65_537) {
                segSize = needed;
            } else if (needed - 65_537 < 4) {
                segSize = 65_533;
            } else {
                segSize = 65_537;
            }
            int lengthField = segSize - 2; // includes the 2 length bytes themselves
            result[pos] = (byte) 0xFF;
            result[pos + 1] = (byte) 0xFE; // COM marker
            result[pos + 2] = (byte) ((lengthField >> 8) & 0xFF);
            result[pos + 3] = (byte) (lengthField & 0xFF);
            // remaining payload bytes stay 0x00 (valid COM comment bytes)
            pos += segSize;
            needed -= segSize;
        }
        System.arraycopy(BASE_JPEG, insertPos, result, pos, BASE_JPEG.length - insertPos);
        return result;
    }

    static byte[] validSmallJpeg() {
        return BASE_JPEG.clone();
    }

    static byte[] validPng() {
        return SAMPLE_PNG.clone();
    }

    static byte[] validGif() {
        return SAMPLE_GIF.clone();
    }

    static byte[] samplePdf() {
        return SAMPLE_PDF.clone();
    }

    private static byte[] generateBaseImage(String format) {
        try {
            BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(new Color(0x1E, 0x88, 0xE5));
            g.fillRect(0, 0, 8, 8);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(img, format, out)) {
                throw new IllegalStateException("No ImageIO writer for " + format);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
