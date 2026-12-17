package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** FEAT-001 AC-22..AC-24, AC-26, AC-27 (BR-20, BR-21, BR-23, BR-24), default configuration. */
@Tag("FEAT-001")
class FEAT001RequestShapeFT extends FunctionalTestBase {

    private static final String VALID_BODY_TEMPLATE = "{\"firstName\":\"Ravi\",\"lastName\":\"Kumar\",\"phone\":\"%s\"}";

    private static Response rawJson(String path, String body) {
        var spec = given().contentType("application/json");
        if (body != null) {
            spec = spec.body(body);
        }
        return spec.post(path);
    }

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

    private String lastBody;

    // ------------------------------------------------------------------ AC-22

    @ParameterizedTest
    @Tag("AC-22")
    @ValueSource(strings = {"{\"phone\": \"98765", "null", "[]", "\"abc\"", "5", "true"})
    void unreadableRegisterBodyIsValidationFailedWithoutFieldErrors(String body) {
        long before = outboxLineCount();

        rawJson(REGISTER, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-22")
    void registerWithNoBodyIsValidationFailedWithoutFieldErrors() {
        long before = outboxLineCount();

        rawJson(REGISTER, null)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @ParameterizedTest
    @Tag("AC-22")
    @ValueSource(strings = {"{\"challengeId\": \"abc", "null", "[]", "\"abc\"", "5"})
    void unreadableVerifyBodyIsValidationFailedWithoutFieldErrorsAndUsesNoTry(String body) {
        String phone = freshPhone();
        String challenge = requestCode(phone);

        rawJson(VERIFY, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        verify(challenge, latestCode(phone)).then().statusCode(201);
    }

    @Test
    @Tag("AC-22")
    void verifyWithNoBodyIsValidationFailedWithoutFieldErrors() {
        rawJson(VERIFY, null)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());
    }

    @Test
    @Tag("AC-22")
    void emptyObjectOnRegisterListsFirstNameAndPhone() {
        long before = outboxLineCount();

        rawJson(REGISTER, "{}")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItems("firstName", "phone"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-22")
    void emptyObjectOnVerifyListsChallengeIdAndCode() {
        rawJson(VERIFY, "{}")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItems("challengeId", "code"));
    }

    // ------------------------------------------------------------------ AC-23

    @ParameterizedTest
    @Tag("AC-23")
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded", "application/xml"})
    void registerWithANonJsonContentTypeIs415AndIssuesNoCode(String contentType) throws Exception {
        String phone = freshPhone();

        int status = postWithContentType(REGISTER, contentType, VALID_BODY_TEMPLATE.formatted(phone));

        assertThat(status).isEqualTo(415);
        Claims problem = new Claims(lastBody);
        assertThat(problem.str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(problem.str("requestId")).isNotBlank();
        assertThat(codesFor(phone)).isEmpty();
    }

    @Test
    @Tag("AC-23")
    void registerWithNoContentTypeIs415AndIssuesNoCode() throws Exception {
        String phone = freshPhone();

        int status = postWithContentType(REGISTER, null, VALID_BODY_TEMPLATE.formatted(phone));

        assertThat(status).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(codesFor(phone)).isEmpty();
    }

    @Test
    @Tag("AC-23")
    void jsonWithACharsetIsAccepted() throws Exception {
        String phone = freshPhone();

        int status = postWithContentType(REGISTER, "application/json;charset=UTF-8", VALID_BODY_TEMPLATE.formatted(phone));

        assertThat(status).isEqualTo(202);
        assertThat(codesFor(phone)).hasSize(1);
    }

    @Test
    @Tag("AC-23")
    void verifyWithANonJsonContentTypeIs415AndUsesNoTry() throws Exception {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);

        int status = postWithContentType(
                VERIFY, "text/plain", "{\"challengeId\":\"" + challenge + "\",\"code\":\"" + right + "\"}");

        assertThat(status).isEqualTo(415);
        assertThat(new Claims(lastBody).str("errorCode")).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-23")
    void contentTypeIsCheckedBeforeTheBody() throws Exception {
        int status = postWithContentType(REGISTER, "text/plain", "{ not json");

        assertThat(status).isEqualTo(415);
    }

    // ------------------------------------------------------------------ AC-24

    @Test
    @Tag("AC-24")
    void upperCaseChallengeIdIsTheSameChallenge() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        assertThat(challenge).isEqualTo(challenge.toLowerCase());

        verify(challenge.toUpperCase(), latestCode(phone)).then().statusCode(201);
    }

    @Test
    @Tag("AC-24")
    void mixedCaseChallengeIdBehavesLikeLowerCaseForWrongCodes() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        String mixed = mixCase(challenge);

        verify(mixed, wrongCodeFor(right))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(2));
        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-24")
    void upperCaseReplayOfAUsedChallengeIsOtpExpired() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        verify(challenge, right).then().statusCode(201);

        verify(challenge.toUpperCase(), right).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    private static String mixCase(String uuid) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < uuid.length(); i++) {
            char c = uuid.charAt(i);
            sb.append(i % 2 == 0 ? Character.toUpperCase(c) : c);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ AC-26

    @ParameterizedTest
    @Tag("AC-26")
    @ValueSource(strings = {"abc.def.ghi", "", "not a token", "Bearer"})
    void malformedBearerTokenIsIgnoredOnRegisterAndVerify(String token) {
        assertBearerIgnored("Bearer " + token);
    }

    @Test
    @Tag("AC-26")
    void aNonBearerAuthorizationHeaderIsIgnored() {
        assertBearerIgnored("Basic dXNlcjpwYXNz");
    }

    @Test
    @Tag("AC-26")
    void tokenSignedWithAnotherKeyIsIgnored() throws Exception {
        assertBearerIgnored("Bearer " + forgedToken("some-other-key-that-is-long-enough-for-hs256-1234567890"));
    }

    @Test
    @Tag("AC-26")
    void validTokenOfAnotherUserChangesNothingAndTheNewAccountGetsItsOwnSubject() {
        String otherPhone = freshPhone();
        String otherJwt = verify(requestCode(otherPhone), latestCode(otherPhone)).path("accessToken");
        String otherSub = jwtPayload(otherJwt).str("sub");
        String phone = freshPhone();

        String challenge = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + otherJwt)
                .body(registerBody("Ravi", "Kumar", phone))
                .post(REGISTER)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        Response verified = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + otherJwt)
                .body(Map.of("challengeId", challenge, "code", latestCode(phone)))
                .post(VERIFY);

        verified.then().statusCode(201).body("firstName", equalTo("Ravi"));
        String newJwt = verified.path("accessToken");
        assertThat(jwtPayload(newJwt).str("sub")).isNotEqualTo(otherSub);
    }

    private void assertBearerIgnored(String authorization) {
        String phone = freshPhone();
        String challenge = given().contentType(ContentType.JSON)
                .header("Authorization", authorization)
                .body(registerBody("Ravi", "Kumar", phone))
                .post(REGISTER)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        given().contentType(ContentType.JSON)
                .header("Authorization", authorization)
                .body(Map.of("challengeId", challenge, "code", latestCode(phone)))
                .post(VERIFY)
                .then()
                .statusCode(201)
                .body("firstName", equalTo("Ravi"));
    }

    private static String forgedToken(String key) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        long now = System.currentTimeMillis() / 1000;
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = enc.encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"roles\":[\"AUCTIONEER\"],\"iat\":"
                        + now + ",\"exp\":" + (now + 600) + "}")
                .getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return header + "." + payload + "." + sig;
    }

    // ------------------------------------------------------------------ AC-27

    @Test
    @Tag("AC-27")
    void phoneAsAJsonNumberIsInvalidPhoneNumber() {
        long before = outboxLineCount();

        postRegister(registerBody("Ravi", "Kumar", 9876543210L))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-27")
    void firstNameAsAnArrayAndPhoneAsANumberListsBothFields() {
        long before = outboxLineCount();

        Map<String, Object> body = registerBody("x", "Kumar", 9876543210L);
        body.put("firstName", List.of("Ravi"));
        postRegister(body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItems("firstName", "phone"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-27")
    void wrongTypedLastNameIsAFailingField() {
        postRegister(Map.of("firstName", "Ravi", "lastName", Map.of("a", 1), "phone", freshPhone()))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("lastName"));
    }

    @Test
    @Tag("AC-27")
    void phoneAsABooleanIsInvalidPhoneNumber() {
        postRegister(registerBody("Ravi", "Kumar", Boolean.TRUE))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    @Tag("AC-27")
    void codeAsAJsonNumberIsRejectedAndUsesNoTry() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);

        postVerify(Map.of("challengeId", challenge, "code", Integer.parseInt(right)))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("code"));

        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-27")
    void challengeIdAsAJsonNumberIsRejectedAndUsesNoTry() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);

        postVerify(Map.of("challengeId", 12345, "code", right))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("challengeId"));

        verify(challenge, right).then().statusCode(201);
    }
}
