package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-011 "Log in with mobile number + OTP": POST /api/v1/auth/login under the default configuration
 * (resend wait 30 s): the register-first refusal, phone validation, the shared resend wait and the
 * refusals-not-counting rule. The 202 body itself needs the wait passed and is covered by
 * {@code loginOfARegisteredNumberAfterTheDefaultWait} below and by FEAT011LoginVerifyFT (short resend wait).
 */
@Tag("FEAT-011")
class FEAT011LoginRequestFT extends FunctionalTestBase {

    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    void unregisteredNumberIsToldToRegisterFirst() {
        String m = freshPhone();
        long before = outboxLineCount();

        Response response = postLogin(Map.of("phone", m));

        response.then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHONE_NOT_REGISTERED"))
                .body("detail", equalTo("This mobile number is not registered. Please register first."))
                .body("requestId", notNullValue());
        assertThat(codesFor(m)).isEmpty();
        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void theRefusalDoesNotLeakTheNumber() {
        String m = freshPhone();

        Response response = postLogin(Map.of("phone", m));

        response.then().statusCode(404);
        assertThat(response.asString()).doesNotContain(m);
    }

    // ------------------------------------------------------------------ AC-3

    @ParameterizedTest
    @Tag("AC-3")
    @ValueSource(strings = {"+919876543210", "09876543210", "98765 43210", "987654321", "5876543210"})
    void malformedPhoneIsRejected(String phone) {
        long before = outboxLineCount();

        postLogin(Map.of("phone", phone))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"))
                .body("requestId", notNullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @ParameterizedTest
    @Tag("AC-3")
    @NullSource
    void nullPhoneIsRejected(String phone) {
        long before = outboxLineCount();
        Map<String, Object> body = new HashMap<>();
        body.put("phone", phone);

        postLogin(body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-3")
    void missingPhoneIsRejected() {
        postLogin(Map.of())
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    @Tag("AC-3")
    void theOldUsernamePasswordBodyHasNoPhoneSoItIsRejected() {
        long before = outboxLineCount();

        postLogin(Map.of("username", "ravi", "password", "pw"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @ParameterizedTest
    @Tag("AC-3")
    @Tag("EDGE")
    @ValueSource(strings = {"919876543210", "98765-43210", "98765432101", "", " 9876543210", "9876543210 ", "٩٨٧٦٥٤٣٢١٠", "abcdefghij"})
    void furtherInvalidPhonesAreRejected(String phone) {
        postLogin(Map.of("phone", phone))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    // ------------------------------------------------------------------ AC-8 (first half: default 30 s wait)

    @Test
    @Tag("AC-8")
    void loginWithinThirtySecondsOfARegisterCodeSharesTheResendWait() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);

        Response login = postLogin(Map.of("phone", n));

        login.then()
                .statusCode(429)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_RATE_LIMITED"))
                .body("requestId", notNullValue())
                .header("Retry-After", notNullValue());
        assertThat(Long.parseLong(login.header("Retry-After"))).isBetween(1L, 30L);
        assertThat(codesFor(n)).hasSize(1); // no second code issued
    }

    // ------------------------------------------------------------------ AC-1 (default wait)

    @Test
    @Tag("AC-1")
    void loginOfARegisteredNumberAfterTheDefaultWait() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(31_000); // the default resend wait of 30 s, as AC-1 states it

        Response response = postLogin(Map.of("phone", n));

        response.then()
                .statusCode(202)
                .body("challengeId", matchesPattern(UUID_PATTERN))
                .body("expiresIn", equalTo(300))
                .body("resendAfter", equalTo(30));
        assertThat(codesFor(n)).hasSize(2);
        assertThat(response.asString()).doesNotContain(latestCode(n));
        assertThat(response.asString()).doesNotContain(n);
    }

    // ------------------------------------------------------------------ AC-10

    @Test
    @Tag("AC-10")
    void sixRefusalsDoNotBlockARegisterForTheSameNumber() {
        String m = freshPhone();
        for (int i = 0; i < 6; i++) {
            postLogin(Map.of("phone", m)).then().statusCode(404).body("errorCode", equalTo("PHONE_NOT_REGISTERED"));
        }

        Response register = postRegister(registerBody("Ravi", "Kumar", m));

        register.then().statusCode(202);
        assertThat(codesFor(m)).hasSize(1);
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void theAccountCreatedRightAfterSixRefusalsWorksNormally() {
        // BR-2: the refusals count for neither the resend wait nor the per-number limits, so the
        // register code issued right after them verifies normally and opens the session.
        String m = freshPhone();
        for (int i = 0; i < 6; i++) {
            postLogin(Map.of("phone", m)).then().statusCode(404);
        }
        String challenge = requestCode("Ravi", "Kumar", m);

        verify(challenge, latestCode(m))
                .then()
                .statusCode(201)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));
    }

    // ------------------------------------------------------------------ EDGE (transport)

    @Test
    @Tag("EDGE")
    void requestIdHeaderIsEchoedByLogin() {
        given().contentType(ContentType.JSON)
                .header("X-Request-Id", "ft-feat011-1")
                .body(Map.of("phone", freshPhone()))
                .post(LOGIN)
                .then()
                .statusCode(404)
                .header("X-Request-Id", equalTo("ft-feat011-1"))
                .body("requestId", equalTo("ft-feat011-1"));
    }

    @Test
    @Tag("EDGE")
    void loginIsPublicAndNeverRequiresAToken() {
        // no Authorization header at all (BR-1): already the case in every test here; make it explicit once
        postLogin(Map.of("phone", freshPhone())).then().statusCode(404);
    }
}
