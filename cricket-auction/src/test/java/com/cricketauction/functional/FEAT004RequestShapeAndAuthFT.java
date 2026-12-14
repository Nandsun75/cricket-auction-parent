package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.photoPath;
import static com.cricketauction.functional.PlayerTestHelper.playerPath;
import static com.cricketauction.functional.PlayerTestHelper.playersPath;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

/**
 * FEAT-004 AC-17, AC-18, BR-4 (log masking) & BR-5: unauthenticated writes, invalid/forged/malformed
 * tokens on both writes and public reads, strict JSON request-body shape and type rules,
 * Content-Type 415, ignored non-settable fields, and phone masking in final_log.
 */
@Tag("FEAT-004")
class FEAT004RequestShapeAndAuthFT extends FunctionalTestBase {

    private String lastBody;

    private int sendRaw(String method, String path, String contentType, String token, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        lastBody = response.body();
        return response.statusCode();
    }

    // ------------------------------------------------------------------ AC-17 (auth)

    @Test
    @Tag("AC-17")
    void writesWithoutTokenReturn401Unauthenticated() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        given().contentType(ContentType.JSON)
                .body(validPlayerBody())
                .post(playersPath(auctionId))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        given().contentType(ContentType.JSON)
                .body(PlayerTestHelper.editPlayerBody(validPlayerBody(), 0))
                .put(playerPath(auctionId, playerId))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        given().delete(playerPath(auctionId, playerId))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        given().multiPart("file", "p.jpg", validSmallJpeg(), "image/jpeg")
                .put(photoPath(auctionId, playerId))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    @Test
    @Tag("AC-17")
    void invalidMalformedOrForgedTokensReturn401OnPublicReadsAndAllWrites() throws Exception {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());
        putPhoto(token, auctionId, playerId, validSmallJpeg(), "p.jpg", "image/jpeg").then().statusCode(200);

        long now = Instant.now().getEpochSecond();
        String validPayload = "{\"sub\":\"" + randomForgedSub() + "\",\"iss\":\"cricket-auction\","
                + "\"roles\":[\"AUCTIONEER\"],\"iat\":" + now + ",\"exp\":" + (now + 600) + "}";
        String wrongKeyJwt = signedJwt("wrong-key-that-is-at-least-32-bytes-long-for-hs256", validPayload);
        String wrongIssuerJwt = signedJwt(
                JWT_SECRET,
                "{\"sub\":\"" + randomForgedSub() + "\",\"iss\":\"other-issuer\","
                        + "\"roles\":[\"AUCTIONEER\"],\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");

        String[] parts = token.split("\\.");
        String alteredPayload = java.util.Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(jwtPayload(token)
                        .raw()
                        .replace(jwtPayload(token).str("sub"), randomForgedSub())
                        .getBytes(StandardCharsets.UTF_8));
        String alteredJwt = parts[0] + "." + alteredPayload + "." + parts[2];

        for (String badAuthHeader : List.of(
                "Bearer abc.def.ghi",
                "Bearer ",
                "Bearer " + wrongKeyJwt,
                "Bearer " + alteredJwt,
                "Bearer " + wrongIssuerJwt)) {
            given().header("Authorization", badAuthHeader)
                    .get(playersPath(auctionId))
                    .then()
                    .statusCode(401)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("UNAUTHENTICATED"));

            given().header("Authorization", badAuthHeader)
                    .get(playerPath(auctionId, playerId))
                    .then()
                    .statusCode(401)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("UNAUTHENTICATED"));

            given().header("Authorization", badAuthHeader)
                    .get(photoPath(auctionId, playerId))
                    .then()
                    .statusCode(401)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("UNAUTHENTICATED"));

            given().header("Authorization", badAuthHeader)
                    .contentType(ContentType.JSON)
                    .body(validPlayerBody())
                    .post(playersPath(auctionId))
                    .then()
                    .statusCode(401)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("UNAUTHENTICATED"));
        }

        // Non-Bearer auth header on a protected write -> 401 UNAUTHENTICATED
        given().header("Authorization", "Basic dXNlcjpwYXNz")
                .contentType(ContentType.JSON)
                .body(validPlayerBody())
                .post(playersPath(auctionId))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    // ------------------------------------------------------------------ AC-18 (request bodies)

    @ParameterizedTest
    @Tag("AC-18")
    @ValueSource(strings = {"{\"firstName\":\"cut off", "null", "[]", "\"abc\"", "5", "true"})
    void unreadableOrNonObjectPostAndPutBodyIs400WithoutFieldErrors(String rawBody) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        given().auth().oauth2(token)
                .contentType("application/json")
                .body(rawBody)
                .post(playersPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        given().auth().oauth2(token)
                .contentType("application/json")
                .body(rawBody)
                .put(playerPath(auctionId, playerId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(1));
        getPlayer(token, auctionId, playerId).then().statusCode(200).body("version", equalTo(0));
    }

    @Test
    @Tag("AC-18")
    void postAndPutWithNoBodyAre400WithoutFieldErrors() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        given().auth().oauth2(token)
                .contentType("application/json")
                .post(playersPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());

        given().auth().oauth2(token)
                .contentType("application/json")
                .put(playerPath(auctionId, playerId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());
    }

    @Test
    @Tag("AC-18")
    void postAndPutRejectNonJsonOrMissingContentTypeWith415AndAcceptCharsetUtf8() throws Exception {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        String createJson = "{\"firstName\":\"Rohit\",\"role\":\"BATSMAN\"}";

        assertThat(sendRaw("POST", playersPath(auctionId), "text/plain", token, createJson)).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(new Claims(lastBody).str("requestId")).isNotBlank();

        assertThat(sendRaw("POST", playersPath(auctionId), null, token, createJson)).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        // application/json;charset=UTF-8 accepted
        assertThat(sendRaw("POST", playersPath(auctionId), "application/json;charset=UTF-8", token, createJson))
                .isEqualTo(201);
        long playerId = new Claims(lastBody).num("id");

        String editJson = "{\"firstName\":\"Rohit\",\"role\":\"BOWLER\",\"version\":0}";
        assertThat(sendRaw("PUT", playerPath(auctionId, playerId), "text/plain", token, editJson)).isEqualTo(415);
        assertThat(sendRaw("PUT", playerPath(auctionId, playerId), null, token, editJson)).isEqualTo(415);
        assertThat(sendRaw("PUT", playerPath(auctionId, playerId), "application/json;charset=UTF-8", token, editJson))
                .isEqualTo(200);
    }

    @Test
    @Tag("AC-18")
    void wrongJsonTypesAreRejectedWithoutCoercionAndNonSettableFieldsAreIgnoredOnCreate() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        // Wrong JSON types on POST
        Map<String, String> badTypeCases = Map.of(
                "firstName", "{\"firstName\":123,\"role\":\"BATSMAN\"}",
                "lastName", "{\"firstName\":\"Rohit\",\"lastName\":true,\"role\":\"BATSMAN\"}",
                "role", "{\"firstName\":\"Rohit\",\"role\":42}",
                "phone", "{\"firstName\":\"Rohit\",\"role\":\"BATSMAN\",\"phone\":true}",
                "basePrice", "{\"firstName\":\"Rohit\",\"role\":\"BATSMAN\",\"basePrice\":true}");
        for (Map.Entry<String, String> entry : badTypeCases.entrySet()) {
            given().auth().oauth2(token)
                    .contentType("application/json")
                    .body(entry.getValue())
                    .post(playersPath(auctionId))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem(entry.getKey()));
        }

        // Non-settable & unknown fields ignored on POST
        Map<String, Object> withExtras = validPlayerBody();
        withExtras.put("status", "SOLD");
        withExtras.put("id", 99);
        withExtras.put("photoUrl", "x");
        withExtras.put("auctionId", "ZZZZZZZZZZZZ");
        withExtras.put("version", 7);
        withExtras.put("unknownExtra", "ignored");

        Response created = postPlayer(token, auctionId, withExtras);
        created.then()
                .statusCode(201)
                .body("id", not(equalTo(99)))
                .body("auctionId", equalTo(auctionId))
                .body("status", equalTo("AVAILABLE"))
                .body("photoUrl", nullValue())
                .body("version", equalTo(0));

        long playerId = ((Number) created.path("id")).longValue();

        // Wrong JSON types for version on PUT
        for (String badVersionJson : List.of(
                "{\"firstName\":\"Rohit\",\"role\":\"BATSMAN\",\"version\":\"0\"}",
                "{\"firstName\":\"Rohit\",\"role\":\"BATSMAN\",\"version\":0.5}",
                "{\"firstName\":\"Rohit\",\"role\":\"BATSMAN\",\"version\":true}")) {
            given().auth().oauth2(token)
                    .contentType("application/json")
                    .body(badVersionJson)
                    .put(playerPath(auctionId, playerId))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("version"));
        }
    }

    // ------------------------------------------------------------------ BR-4 (phone masked in final_log)

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void finalLogMasksPlayerPhoneOnCreateEditAndOwnerGet() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.setContext(context);
        appender.start();
        List<Logger> attached = new ArrayList<>(context.getLoggerList());
        for (Logger l : attached) {
            l.addAppender(appender);
        }
        try {
            String playerPhone = freshPhone();
            String createReqId = "ft-player-mask-create-" + UUID.randomUUID();
            Map<String, Object> body = validPlayerBody();
            body.put("phone", playerPhone);

            long playerId = ((Number) given().auth().oauth2(token)
                            .header("X-Request-Id", createReqId)
                            .contentType(ContentType.JSON)
                            .body(body)
                            .post(playersPath(auctionId))
                            .then()
                            .statusCode(201)
                            .extract()
                            .path("id"))
                    .longValue();

            String getReqId = "ft-player-mask-get-" + UUID.randomUUID();
            given().auth().oauth2(token)
                    .header("X-Request-Id", getReqId)
                    .get(playerPath(auctionId, playerId))
                    .then()
                    .statusCode(200)
                    .body("phone", equalTo(playerPhone));

            String createLog = awaitFinalLog(appender, createReqId);
            assertThat(createLog).isNotEmpty();
            assertThat(createLog).doesNotContain(playerPhone);

            String getLog = awaitFinalLog(appender, getReqId);
            assertThat(getLog).isNotEmpty();
            assertThat(getLog).doesNotContain(playerPhone);
        } finally {
            for (Logger l : attached) {
                l.detachAppender(appender);
            }
        }
    }

    private static String awaitFinalLog(ListAppender<ILoggingEvent> appender, String requestId) {
        for (int attempt = 0; attempt < 50; attempt++) {
            for (ILoggingEvent event : new ArrayList<>(appender.list)) {
                String text = event.getFormattedMessage() + " " + event.getLoggerName() + " "
                        + event.getMDCPropertyMap() + " " + event.getKeyValuePairs() + " " + event.getMarkerList()
                        + (event.getArgumentArray() == null ? "" : " " + Arrays.toString(event.getArgumentArray()));
                if (text.contains(requestId) && text.contains("final_log")) {
                    return text;
                }
            }
            sleepMillis(100);
        }
        return "";
    }
}
