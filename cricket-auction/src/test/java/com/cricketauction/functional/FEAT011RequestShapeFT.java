package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.response.Response;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-011 AC-14 (BR-10) and AC-18 (BR-13): unreadable bodies, Content-Type handling and strict JSON
 * types on /login and /login/verify, default configuration.
 */
@Tag("FEAT-011")
class FEAT011RequestShapeFT extends FunctionalTestBase {

    private static Response rawJson(String path, String body) {
        var spec = given().contentType("application/json");
        if (body != null) {
            spec = spec.body(body);
        }
        return spec.post(path);
    }

    private String lastBody;

    /** Sends a POST with exactly the given Content-Type (null = no Content-Type header at all). */
    private int postWithContentType(String path, String contentType, String body) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        lastBody = response.body();
        return response.statusCode();
    }

    // ------------------------------------------------------------------ AC-14: not JSON / not a JSON object

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"{\"phone\": \"98765", "null", "[]", "\"9876543210\"", "5", "true"})
    void unreadableLoginBodyIsValidationFailedWithoutFieldErrors(String body) {
        long before = outboxLineCount();

        rawJson(LOGIN, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-14")
    void loginWithNoBodyIsValidationFailedWithoutFieldErrors() {
        long before = outboxLineCount();

        rawJson(LOGIN, null)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"{\"challengeId\": \"abc", "null", "[]", "\"abc\"", "5", "true"})
    void unreadableLoginVerifyBodyIsValidationFailedWithoutFieldErrors(String body) {
        rawJson(LOGIN_VERIFY, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());
    }

    @Test
    @Tag("AC-14")
    void loginVerifyWithNoBodyIsValidationFailedWithoutFieldErrors() {
        rawJson(LOGIN_VERIFY, null)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());
    }

    // ------------------------------------------------------------------ AC-14: Content-Type

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded", "application/xml"})
    void loginWithANonJsonContentTypeIs415AndIssuesNoCode(String contentType) throws Exception {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        long before = outboxLineCount();

        int status = postWithContentType(LOGIN, contentType, "{\"phone\":\"" + n + "\"}");

        assertThat(status).isEqualTo(415);
        Claims problem = new Claims(lastBody);
        assertThat(problem.str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(problem.str("requestId")).isNotBlank();
        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-14")
    void loginWithNoContentTypeIs415AndIssuesNoCode() throws Exception {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        long before = outboxLineCount();

        int status = postWithContentType(LOGIN, null, "{\"phone\":\"" + n + "\"}");

        assertThat(status).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-14")
    void jsonWithACharsetIsAcceptedOnLogin() throws Exception {
        // an unregistered number reaches the registration check (404), which proves the Content-Type
        // with a charset was accepted and the body was actually parsed
        String m = freshPhone();

        int status = postWithContentType(LOGIN, "application/json;charset=UTF-8", "{\"phone\":\"" + m + "\"}");

        assertThat(status).isEqualTo(404);
        assertThat(codesFor(m)).isEmpty();
    }

    @Test
    @Tag("AC-14")
    void loginVerifyWithANonJsonContentTypeIs415() throws Exception {
        int status = postWithContentType(LOGIN_VERIFY, "text/plain", "{\"challengeId\":\"abc\",\"code\":\"123456\"}");

        assertThat(status).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void contentTypeIsCheckedBeforeTheBody() throws Exception {
        int status = postWithContentType(LOGIN, "text/plain", "{ not json");

        assertThat(status).isEqualTo(415);
    }

    // ------------------------------------------------------------------ AC-14: the empty object

    @Test
    @Tag("AC-14")
    void emptyObjectOnLoginIsInvalidPhoneNumber() {
        long before = outboxLineCount();

        rawJson(LOGIN, "{}")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-14")
    void emptyObjectOnLoginVerifyListsChallengeIdAndCode() {
        rawJson(LOGIN_VERIFY, "{}")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItems("challengeId", "code"));
    }

    // ------------------------------------------------------------------ AC-18 (login half): strict JSON types

    @Test
    @Tag("AC-18")
    void phoneAsAJsonNumberIsInvalidPhoneNumber() {
        long before = outboxLineCount();

        postLogin(Map.of("phone", 9876543210L))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-18")
    @Tag("EDGE")
    void phoneAsABooleanIsInvalidPhoneNumber() {
        postLogin(Map.of("phone", Boolean.TRUE))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    @Tag("AC-18")
    @Tag("EDGE")
    void phoneAsAnArrayIsInvalidPhoneNumber() {
        postLogin(Map.of("phone", List.of("9876543210")))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }
}
