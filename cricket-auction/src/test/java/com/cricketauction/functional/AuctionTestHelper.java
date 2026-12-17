package com.cricketauction.functional;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Shared HTTP-only helpers and fixtures for FEAT-002 (and later EPIC-001) functional tests.
 * Owned by the functional-tester agent; never imports application classes.
 */
final class AuctionTestHelper {

    static final String AUCTIONS = "/api/v1/auctions";
    static final String PUBLIC_ID_REGEX = "^[A-Za-z0-9]{12}$";
    static final String ROUND_AMOUNT_MESSAGE = "must be a round number such as 1,000, 2,000 or 5,000";

    private AuctionTestHelper() {}

    /** Registers a fresh user once (FEAT-001) and returns their single access token (never re-logs in). */
    static String registerAuctioneer(String firstName, String lastName) {
        String phone = FunctionalTestSupport.freshPhone();
        Response response = FunctionalTestSupport.registerUser(firstName, lastName, phone);
        response.then().statusCode(201);
        return response.path("accessToken");
    }

    static String registerAuctioneer() {
        return registerAuctioneer("Ravi", "Kumar");
    }

    /** A UTC instant offset from now, truncated to whole seconds for clean ISO-8601 round-tripping. */
    static Instant futureInstant(long amount, ChronoUnit unit) {
        return Instant.now().plus(amount, unit).truncatedTo(ChronoUnit.SECONDS);
    }

    static Instant pastInstant(long amount, ChronoUnit unit) {
        return Instant.now().minus(amount, unit).truncatedTo(ChronoUnit.SECONDS);
    }

    /** The story's "Valid body" (no bidSlabs). Mutable map so tests can override individual fields. */
    static Map<String, Object> validCreateBody() {
        return validCreateBody("City Premier League 2027", futureInstant(1, ChronoUnit.DAYS));
    }

    static Map<String, Object> validCreateBody(String name, Instant scheduledStartAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("scheduledStartAt", scheduledStartAt.toString());
        body.put("budgetPerTeam", 100_000L);
        body.put("minPlayersPerTeam", 11);
        body.put("maxPlayersPerTeam", 15);
        body.put("minBid", 1_000L);
        body.put("bidIncrement", 500L);
        return body;
    }

    /** The story's "Slab body": valid body plus two default slabs. */
    static Map<String, Object> slabCreateBody() {
        Map<String, Object> body = validCreateBody();
        body.put("bidSlabs", List.of(slab(10_000L, 1_000L), slab(50_000L, 5_000L)));
        return body;
    }

    static Map<String, Object> slab(Object fromAmount, Object increment) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fromAmount", fromAmount);
        m.put("increment", increment);
        return m;
    }

    /** Builds a PUT body from a base map plus the required version. */
    static Map<String, Object> editBody(Map<String, Object> base, Object version) {
        Map<String, Object> body = new LinkedHashMap<>(base);
        body.put("version", version);
        return body;
    }

    // ---------------------------------------------------------------- HTTP wrappers

    static Response postAuction(String token, Object body) {
        return given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(body)
                .post(AUCTIONS);
    }

    static Response getAuction(String id) {
        return given().get(AUCTIONS + "/" + id);
    }

    static Response getAuction(String token, String id) {
        return given().auth().oauth2(token).get(AUCTIONS + "/" + id);
    }

    static Response listAuctions(String token) {
        return given().auth().oauth2(token).get(AUCTIONS);
    }

    static Response putAuction(String token, String id, Object body) {
        return given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(body)
                .put(AUCTIONS + "/" + id);
    }

    static Response deleteAuction(String token, String id) {
        return given().auth().oauth2(token).delete(AUCTIONS + "/" + id);
    }

    /** Creates an auction expecting 201 and returns the full response. */
    static Response createAuction(String token, Map<String, Object> body) {
        Response response = postAuction(token, body);
        response.then().statusCode(201);
        return response;
    }

    /** Creates an auction expecting 201 and returns its 12-character public id. */
    static String createAuctionId(String token, Map<String, Object> body) {
        return createAuction(token, body).path("id");
    }

    /** Builds an HS256 JWT with the given key and payload JSON (for forged/wrong-issuer auth tests). */
    static String signedJwt(String key, String payloadJson) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return header + "." + payload + "." + sig;
    }

    static String randomForgedSub() {
        return UUID.randomUUID().toString();
    }
}
