package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-002 AC-12 & BR-12: strict JSON request-body rules on POST and PUT /api/v1/auctions:
 * Content-Type 415, unreadable/non-object bodies 400 without fieldErrors, strict JSON types with
 * no coercion, and ignored non-settable/unknown fields.
 */
@Tag("FEAT-002")
class FEAT002RequestShapeFT extends FunctionalTestBase {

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

    private static String validJson(String extraFields) {
        String start = futureInstant(2, ChronoUnit.DAYS).toString();
        String base = "\"name\":\"Shape Cup\",\"scheduledStartAt\":\"" + start + "\","
                + "\"budgetPerTeam\":100000,\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,"
                + "\"minBid\":1000,\"bidIncrement\":500";
        return extraFields == null || extraFields.isEmpty()
                ? "{" + base + "}"
                : "{" + base + "," + extraFields + "}";
    }

    // ------------------------------------------------------------------ AC-12 (POST unreadable bodies)

    @ParameterizedTest
    @Tag("AC-12")
    @ValueSource(strings = {"{\"name\":\"cut off", "null", "[]", "\"abc\"", "5", "true"})
    void unreadableOrNonObjectPostBodyIs400WithoutFieldErrors(String rawBody) {
        String token = registerAuctioneer();

        given().auth().oauth2(token)
                .contentType("application/json")
                .body(rawBody)
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-12")
    void postWithNoBodyIs400WithoutFieldErrors() {
        String token = registerAuctioneer();

        given().auth().oauth2(token)
                .contentType("application/json")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    // ------------------------------------------------------------------ AC-12 (Content-Type on POST & PUT)

    @Test
    @Tag("AC-12")
    void postWithNonJsonOrMissingContentTypeIs415AndCreatesNothing() throws Exception {
        String token = registerAuctioneer();
        String json = validJson("");

        assertThat(sendRaw("POST", AUCTIONS, "text/plain", token, json)).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(new Claims(lastBody).str("requestId")).isNotBlank();

        assertThat(sendRaw("POST", AUCTIONS, null, token, json)).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void postAndPutAcceptApplicationJsonWithCharset() throws Exception {
        String token = registerAuctioneer();

        assertThat(sendRaw("POST", AUCTIONS, "application/json;charset=UTF-8", token, validJson("")))
                .isEqualTo(201);
        String id = new Claims(lastBody).str("id");

        assertThat(sendRaw("PUT", AUCTIONS + "/" + id, "application/json;charset=UTF-8", token,
                validJson("\"version\":0")))
                .isEqualTo(200);
    }

    // ------------------------------------------------------------------ AC-12 (strict JSON types, no coercion)

    @Test
    @Tag("AC-12")
    void wrongJsonTypesOnPostAreRejectedWithoutCoercionAndCreateNothing() {
        String token = registerAuctioneer();
        String start = futureInstant(2, ChronoUnit.DAYS).toString();

        // String for integer budgetPerTeam
        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":\"100000\","
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,\"minBid\":1000,\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));

        // Decimal for integer budgetPerTeam
        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":100000.5,"
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,\"minBid\":1000,\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));

        // Number for string name
        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":123,\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":100000,"
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,\"minBid\":1000,\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        // Overflow beyond 64-bit integer
        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":99999999999999999999,"
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,\"minBid\":1000,\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));

        // Wrong types on remaining integer fields
        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":100000,"
                        + "\"minPlayersPerTeam\":\"11\",\"maxPlayersPerTeam\":15,\"minBid\":1000,\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("minPlayersPerTeam"));

        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":100000,"
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15.5,\"minBid\":1000,\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("maxPlayersPerTeam"));

        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":100000,"
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,\"minBid\":\"1000\",\"bidIncrement\":500}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("minBid"));

        given().auth().oauth2(token).contentType("application/json")
                .body("{\"name\":\"A\",\"scheduledStartAt\":\"" + start + "\",\"budgetPerTeam\":100000,"
                        + "\"minPlayersPerTeam\":11,\"maxPlayersPerTeam\":15,\"minBid\":1000,\"bidIncrement\":true}")
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidIncrement"));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    // ------------------------------------------------------------------ AC-12 (non-settable & unknown fields ignored)

    @Test
    @Tag("AC-12")
    void nonSettableAndUnknownFieldsAreIgnoredOnCreateAndEdit() {
        String token = registerAuctioneer();
        Map<String, Object> createBody = validCreateBody();
        createBody.put("status", "LIVE");
        createBody.put("version", 7);
        createBody.put("completedAt", "2026-12-20T00:00:00Z");
        createBody.put("startedAt", "2026-12-20T00:00:00Z");
        createBody.put("id", "ZZZZZZZZZZZZ");
        createBody.put("canManage", false);
        createBody.put("unknownExtra", "should be ignored");

        String id = postAuction(token, createBody)
                .then()
                .statusCode(201)
                .body("id", not(equalTo("ZZZZZZZZZZZZ")))
                .body("status", equalTo("DRAFT"))
                .body("version", equalTo(0))
                .body("canManage", equalTo(true))
                .body("timing", not(hasKey("startedAt")))
                .body("timing", not(hasKey("completedAt")))
                .extract()
                .path("id");

        Map<String, Object> editBody = validCreateBody();
        editBody.put("version", 0);
        editBody.put("status", "COMPLETED");
        editBody.put("completedAt", "2026-12-20T00:00:00Z");
        editBody.put("city", "Mumbai");
        editBody.put("unknownExtra", 42);

        putAuction(token, id, editBody)
                .then()
                .statusCode(200)
                .body("status", equalTo("DRAFT"))
                .body("version", equalTo(1))
                .body("$", not(hasKey("city")));
    }

    // ------------------------------------------------------------------ BR-12 (PUT body shape & Content-Type)

    @ParameterizedTest
    @Tag("AC-12")
    @Tag("EDGE")
    @ValueSource(strings = {"{\"name\":\"broken", "null", "[]", "\"str\"", "5"})
    void unreadableOrNonObjectPutBodyIs400WithoutFieldErrorsAndChangesNothing(String rawBody) {
        String token = registerAuctioneer();
        String id = createAuctionId(token, validCreateBody());

        given().auth().oauth2(token)
                .contentType("application/json")
                .body(rawBody)
                .put(AUCTIONS + "/" + id)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());

        getAuction(token, id).then().statusCode(200).body("version", equalTo(0));
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void putWithBadContentTypeOrNoBodyOrWrongTypedVersionLeavesAuctionUnchanged() throws Exception {
        String token = registerAuctioneer();
        String id = createAuctionId(token, validCreateBody());

        assertThat(sendRaw("PUT", AUCTIONS + "/" + id, "text/plain", token, validJson("\"version\":0")))
                .isEqualTo(415);
        assertThat(sendRaw("PUT", AUCTIONS + "/" + id, null, token, validJson("\"version\":0")))
                .isEqualTo(415);

        given().auth().oauth2(token).contentType("application/json")
                .put(AUCTIONS + "/" + id)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());

        given().auth().oauth2(token).contentType("application/json")
                .body(validJson("\"version\":\"0\""))
                .put(AUCTIONS + "/" + id)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        given().auth().oauth2(token).contentType("application/json")
                .body(validJson("\"version\":0.5"))
                .put(AUCTIONS + "/" + id)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        getAuction(token, id).then().statusCode(200).body("version", equalTo(0));
    }
}
