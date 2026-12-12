package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-012 AC-17..AC-19 (BR-11..BR-13, added after reopening): request bodies, Content-Type and JSON types
 * on /refresh and /logout, the /logout check order (access token before the body) and /refresh ignoring
 * the Authorization header. Default configuration.
 */
@Tag("FEAT-012")
class FEAT012RequestShapeFT extends FunctionalTestBase {

    private String lastBody;

    /** POST with exactly the given Content-Type and Authorization (null = header absent). */
    private int postRaw(String path, String contentType, String authorization, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        if (authorization != null) {
            b.header("Authorization", authorization);
        }
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        lastBody = response.body();
        return response.statusCode();
    }

    /** A session as a small holder: access token + refresh token. */
    private record Session(String access, String refresh) {}

    private Session newSession(String first, String last) {
        String n = freshPhone();
        Response r = registerUser(first, last, n);
        r.then().statusCode(201);
        return new Session(r.path("accessToken"), r.path("refreshToken"));
    }

    // ------------------------------------------------------------------ AC-17 (unreadable bodies on /refresh)

    @ParameterizedTest
    @Tag("AC-17")
    @ValueSource(strings = {"{\"refreshToken\": \"abc", "null", "[]", "\"abc\"", "5", "true"})
    void unreadableRefreshBodyIsValidationFailedWithoutFieldErrors(String body) {
        Session s = newSession("Ravi", "Kumar");

        given().contentType("application/json").body(body).post(REFRESH)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        // nothing was rotated or ended
        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-17")
    void refreshWithNoBodyIsValidationFailedWithoutFieldErrors() {
        Session s = newSession("Ravi", "Kumar");

        given().contentType("application/json").post(REFRESH)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        refresh(s.refresh()).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-17 (Content-Type on /refresh)

    @Test
    @Tag("AC-17")
    void refreshWithANonJsonContentTypeIs415AndRotatesNothing() throws Exception {
        Session s = newSession("Ravi", "Kumar");
        String body = "{\"refreshToken\":\"" + s.refresh() + "\"}";

        int status = postRaw(REFRESH, "text/plain", null, body);

        assertThat(status).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(new Claims(lastBody).str("requestId")).isNotBlank();
        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-17")
    void refreshWithNoContentTypeIs415AndRotatesNothing() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int status = postRaw(REFRESH, null, null, "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(415);
        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-17")
    @Tag("EDGE")
    void refreshWithAJsonCharsetIsAccepted() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int status = postRaw(REFRESH, "application/json;charset=UTF-8", null,
                "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(200);
    }

    // ------------------------------------------------------------------ AC-17 (wrong JSON types on /refresh)

    @ParameterizedTest
    @Tag("AC-17")
    @ValueSource(strings = {"12345", "true", "[]", "{}"})
    void aWrongTypedRefreshTokenIsAValidationErrorNamingIt(String rawValue) {
        Session s = newSession("Ravi", "Kumar");
        String body = "{\"refreshToken\":" + rawValue + ",\"x\":\"" + s.refresh() + "\"}";

        // x is an unknown field (ignored); the typed refreshToken is the failure
        given().contentType("application/json").body(body).post(REFRESH)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("refreshToken"));

        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-17")
    void aNullRefreshTokenIsAValidationErrorNamingIt() {
        given().contentType("application/json").body("{\"refreshToken\":null}").post(REFRESH)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("refreshToken"));
    }

    // ------------------------------------------------------------------ AC-18 (/refresh ignores Authorization)

    @Test
    @Tag("AC-18")
    void aMalformedBearerIsIgnoredByRefresh() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int status = postRaw(REFRESH, "application/json", "Bearer abc.def.ghi",
                "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(200);
    }

    @Test
    @Tag("AC-18")
    void aWrongKeyTokenIsIgnoredByRefresh() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int status = postRaw(REFRESH, "application/json",
                "Bearer " + signedToken("another-key-that-is-long-enough-for-hs256-1234567890", 600),
                "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(200);
    }

    @Test
    @Tag("AC-18")
    void anExpiredAccessTokenIsIgnoredByRefresh() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        // correctly signed with this context's key, exp 1 h in the past (beyond the 60 s skew)
        int status = postRaw(REFRESH, "application/json",
                "Bearer " + signedToken(JWT_SECRET, -3600),
                "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(200);
    }

    @Test
    @Tag("AC-18")
    void anotherUsersValidAccessTokenChangesNothingAndTheSubjectIsTheRefreshTokenOwner() {
        Session u = newSession("Ravi", "Kumar");
        String uSub = jwtPayload(u.access()).str("sub");
        Session v = newSession("Asha", "Rao");

        Response response = given().auth().oauth2(v.access())
                .contentType(ContentType.JSON)
                .body(java.util.Map.of("refreshToken", u.refresh()))
                .post(REFRESH);

        response.then().statusCode(200).body("tokenType", equalTo("Bearer"));
        assertThat(jwtPayload(response.path("accessToken").toString()).str("sub")).isEqualTo(uSub);
    }

    // ------------------------------------------------------------------ AC-19 (/logout body and check order)

    @Test
    @Tag("AC-19")
    void withoutAnAccessTokenTheBodyIsNeverRead() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int invalidJson = postRaw(LOGOUT, "application/json", null, "{ not json");
        assertThat(invalidJson).isEqualTo(401);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNAUTHENTICATED");

        int textPlain = postRaw(LOGOUT, "text/plain", null, "{\"refreshToken\":\"" + s.refresh() + "\"}");
        assertThat(textPlain).isEqualTo(401);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNAUTHENTICATED");

        refresh(s.refresh()).then().statusCode(200); // the session was not ended
    }

    @ParameterizedTest
    @Tag("AC-19")
    @ValueSource(strings = {"{\"refreshToken\": \"abc", "null", "[]", "5"})
    void withAValidAccessTokenAnUnreadableBodyIsValidationFailedWithoutFieldErrors(String body) {
        Session s = newSession("Ravi", "Kumar");

        given().auth().oauth2(s.access()).contentType("application/json").body(body).post(LOGOUT)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-19")
    void withAValidAccessTokenAndNoBodyTheLogoutIsAValidationError() {
        Session s = newSession("Ravi", "Kumar");

        given().auth().oauth2(s.access()).contentType("application/json").post(LOGOUT)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors", nullValue());

        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-19")
    void withAValidAccessTokenANonJsonContentTypeIs415() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int status = postRaw(LOGOUT, "text/plain", "Bearer " + s.access(),
                "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        // the Content-Type is checked before the body: bad CT + invalid JSON is still 415
        int badBody = postRaw(LOGOUT, "text/plain", "Bearer " + s.access(), "{ not json");
        assertThat(badBody).isEqualTo(415);

        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-19")
    void withAValidAccessTokenAndNoContentTypeTheLogoutIs415() throws Exception {
        Session s = newSession("Ravi", "Kumar");

        int status = postRaw(LOGOUT, null, "Bearer " + s.access(),
                "{\"refreshToken\":\"" + s.refresh() + "\"}");

        assertThat(status).isEqualTo(415);
        refresh(s.refresh()).then().statusCode(200);
    }

    @Test
    @Tag("AC-19")
    void aWrongTypedRefreshTokenOnLogoutIsAValidationErrorNamingIt() {
        Session s = newSession("Ravi", "Kumar");

        given().auth().oauth2(s.access()).contentType(ContentType.JSON)
                .body("{\"refreshToken\":12345}")
                .post(LOGOUT)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("refreshToken"));

        refresh(s.refresh()).then().statusCode(200);
    }

    // ------------------------------------------------------------------ helpers

    /** HS256 JWT with this payload JSON, signed with the given key, iat now and exp now + offsetSeconds. */
    private static String signedToken(String key, long offsetSeconds) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        long now = System.currentTimeMillis() / 1000;
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = enc.encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"roles\":[\"AUCTIONEER\"],"
                + "\"iat\":" + (now - 10) + ",\"exp\":" + (now + offsetSeconds) + "}")
                .getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return header + "." + payload + "." + sig;
    }
}
