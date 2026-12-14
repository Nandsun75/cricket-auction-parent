package com.cricketauction.functional;

import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.extractId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamPath;
import static com.cricketauction.functional.TeamTestHelper.teamsPath;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-003 AC-19 & BR-8: strict JSON request-body rules on POST and PUT /api/v1/auctions/{id}/teams:
 * Content-Type 415, unreadable/non-object/empty bodies 400 without fieldErrors, strict JSON types
 * with no coercion, and ignored unknown / non-settable fields.
 */
@Tag("FEAT-003")
class FEAT003RequestShapeFT extends FunctionalTestBase {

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

    // ------------------------------------------------------------------ AC-19 (unreadable / non-object POST bodies)

    @ParameterizedTest
    @Tag("AC-19")
    @ValueSource(strings = {"{\"name\":\"cut off", "null", "[]", "\"abc\"", "5", "true"})
    void unreadableOrNonObjectPostBodyIs400WithoutFieldErrorsAndCreatesNothing(String rawBody) {
        TestUser a = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(a);

        given().auth().oauth2(a.accessToken())
                .contentType("application/json")
                .body(rawBody)
                .post(teamsPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", empty());
    }

    @Test
    @Tag("AC-19")
    void postWithNoBodyIs400WithoutFieldErrors() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(a);

        given().auth().oauth2(a.accessToken())
                .contentType("application/json")
                .post(teamsPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", empty());
    }

    // ------------------------------------------------------------------ AC-19 (Content-Type on POST & PUT)

    @Test
    @Tag("AC-19")
    void postAndPutWithTextPlainOrMissingContentTypeReturn415AndAcceptJsonWithCharset() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        String validPostJson = "{\"name\":\"Shape Hawks\",\"ownerPhone\":\"" + o1.phone() + "\"}";

        assertThat(sendRaw("POST", teamsPath(auctionId), "text/plain", a.accessToken(), validPostJson))
                .isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(new Claims(lastBody).str("requestId")).isNotBlank();

        assertThat(sendRaw("POST", teamsPath(auctionId), null, a.accessToken(), validPostJson))
                .isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", empty());

        // application/json;charset=UTF-8 succeeds on POST & PUT
        assertThat(sendRaw("POST", teamsPath(auctionId), "application/json;charset=UTF-8", a.accessToken(), validPostJson))
                .isEqualTo(201);
        long teamId = new Claims(lastBody).num("id");

        String validPutJson = "{\"name\":\"Shape Hawks Updated\",\"ownerPhone\":\"" + o1.phone() + "\",\"version\":0}";
        assertThat(sendRaw("PUT", teamPath(auctionId, teamId), "text/plain", a.accessToken(), validPutJson))
                .isEqualTo(415);
        assertThat(sendRaw("PUT", teamPath(auctionId, teamId), null, a.accessToken(), validPutJson))
                .isEqualTo(415);

        assertThat(sendRaw("PUT", teamPath(auctionId, teamId), "application/json;charset=UTF-8", a.accessToken(), validPutJson))
                .isEqualTo(200);
    }

    // ------------------------------------------------------------------ AC-19 (strict JSON types, no coercion)

    @Test
    @Tag("AC-19")
    void wrongJsonTypesOnPostAndPutAreRejectedWithoutCoercion() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);

        // Wrong types for name on POST
        for (String badNameJson : new String[]{"123", "true", "[]", "{}"}) {
            given().auth().oauth2(a.accessToken()).contentType("application/json")
                    .body("{\"name\":" + badNameJson + ",\"ownerPhone\":\"" + o1.phone() + "\"}")
                    .post(teamsPath(auctionId))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("name"));
        }

        // Wrong types for ownerPhone on POST
        for (String badPhoneJson : new String[]{o1.phone(), "true", "[]", "{}"}) {
            given().auth().oauth2(a.accessToken()).contentType("application/json")
                    .body("{\"name\":\"Hyderabad Hawks\",\"ownerPhone\":" + badPhoneJson + "}")
                    .post(teamsPath(auctionId))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("ownerPhone"));
        }

        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", empty());

        // Create a valid team, then test wrong JSON types on PUT (including version)
        long teamId = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        for (String badVersionJson : new String[]{"\"0\"", "0.5", "true", "99999999999999999999"}) {
            given().auth().oauth2(a.accessToken()).contentType("application/json")
                    .body("{\"name\":\"Hyd Hawks\",\"ownerPhone\":\"" + o1.phone() + "\",\"version\":" + badVersionJson + "}")
                    .put(teamPath(auctionId, teamId))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("version"));
        }

        given().auth().oauth2(a.accessToken()).contentType("application/json")
                .body("{\"name\":123,\"ownerPhone\":\"" + o1.phone() + "\",\"version\":0}")
                .put(teamPath(auctionId, teamId))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        given().auth().oauth2(a.accessToken()).contentType("application/json")
                .body("{\"name\":\"Hyd Hawks\",\"ownerPhone\":" + o1.phone() + ",\"version\":0}")
                .put(teamPath(auctionId, teamId))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        getTeam(a.accessToken(), auctionId, teamId).then().statusCode(200).body("version", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-19 (unreadable PUT bodies)

    @ParameterizedTest
    @Tag("AC-19")
    @Tag("EDGE")
    @ValueSource(strings = {"{\"name\":\"broken", "null", "[]", "\"str\"", "5", "true"})
    void unreadableOrNonObjectPutBodyIs400WithoutFieldErrorsAndChangesNothing(String rawBody) {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long teamId = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        given().auth().oauth2(a.accessToken())
                .contentType("application/json")
                .body(rawBody)
                .put(teamPath(auctionId, teamId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());

        given().auth().oauth2(a.accessToken())
                .contentType("application/json")
                .put(teamPath(auctionId, teamId))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());

        getTeam(a.accessToken(), auctionId, teamId).then().statusCode(200).body("version", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-19 (unknown & non-settable fields ignored)

    @Test
    @Tag("AC-19")
    void unknownAndNonSettableFieldsAreIgnoredOnCreateAndEdit() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String auctionId = createDraftAuction(a);

        Map<String, Object> create1 = new LinkedHashMap<>();
        create1.put("name", "Hyderabad Hawks");
        create1.put("ownerPhone", o1.phone());
        create1.put("id", 99);
        create1.put("auctionId", "zzzzzzzzzzzz");
        create1.put("owner", Map.of("name", "X", "status", "ACCEPTED"));
        create1.put("ownerStatus", "ACCEPTED");
        create1.put("logoUrl", "https://evil.example/logo.png");
        create1.put("version", 7);
        create1.put("unknownExtra", "ignored");

        Response r1 = postTeam(a.accessToken(), auctionId, create1);
        r1.then()
                .statusCode(201)
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Hyderabad Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("logoUrl", nullValue())
                .body("version", equalTo(0));
        long id1 = extractId(r1);
        assertThat(r1.getHeader("Location")).endsWith("/api/v1/auctions/" + auctionId + "/teams/" + id1);

        // Sending id=99 again produces a distinct server-generated id (confirming client id is never honored)
        Map<String, Object> create2 = new LinkedHashMap<>();
        create2.put("name", "Mumbai Kings");
        create2.put("ownerPhone", o2.phone());
        create2.put("id", 99);
        Response r2 = postTeam(a.accessToken(), auctionId, create2);
        r2.then().statusCode(201);
        long id2 = extractId(r2);
        assertThat(id2).isNotEqualTo(id1);

        // PUT also ignores non-settable and unknown fields
        Map<String, Object> edit = new LinkedHashMap<>();
        edit.put("name", "Hyderabad Hawks Edited");
        edit.put("ownerPhone", o1.phone());
        edit.put("version", 0);
        edit.put("id", 999999);
        edit.put("auctionId", "zzzzzzzzzzzz");
        edit.put("owner", Map.of("name", "Fake Name", "status", "ACCEPTED"));
        edit.put("ownerStatus", "ACCEPTED");
        edit.put("logoUrl", "https://evil.example/logo.png");
        edit.put("unknownExtra", 42);

        Response edited = putTeam(a.accessToken(), auctionId, id1, edit);
        edited.then()
                .statusCode(200)
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Hyderabad Hawks Edited"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("logoUrl", nullValue())
                .body("version", equalTo(1));
        assertThat(extractId(edited)).isEqualTo(id1);
    }
}
