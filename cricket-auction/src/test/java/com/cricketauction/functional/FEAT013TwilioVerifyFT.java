package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * FEAT-013 AC-1..AC-4, AC-7, AC-8, AC-15 (healthy start), AC-20: the Twilio Verify adapter against a stub.
 * Only answers the breaker counts as successes are used here (approved, pending, 404, max-attempts lock), so the
 * breaker never opens in this context.
 */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013TwilioVerifyFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();

    @DynamicPropertySource
    static void twilioStub(DynamicPropertyRegistry registry) {
        STUB.register(registry);
    }

    @DynamicPropertySource
    static void shortResend(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    @BeforeEach
    void healthyStub() {
        STUB.defaults();
    }

    private static String challengeFor(String phone) {
        return postRegister(registerBody("Ravi", "Kumar", phone)).then().statusCode(202).extract().path("challengeId");
    }

    @Test
    @Tag("AC-1")
    void registerStartsOneVerificationAtTwilioWithBasicAuthAndTheContractFields() {
        String n = freshPhone();

        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202);

        assertThat(STUB.startsTo(n)).hasSize(1);
        TwilioStub.Req start = STUB.startsTo(n).get(0);
        assertThat(start.path()).isEqualTo("/v2/Services/" + TwilioStub.SERVICE_SID + "/Verifications");
        assertThat(start.auth()).isEqualTo(TwilioStub.EXPECTED_AUTH);
        assertThat(start.form()).containsEntry("To", "+91" + n).containsEntry("Channel", "sms").containsEntry("Locale", "en");
        assertThat(STUB.checksTo(n)).isEmpty();
    }

    @Test
    @Tag("AC-1")
    void loginStartsAVerificationForARegisteredNumber() {
        String n = freshPhone();
        registerWithStubbedOtp("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(300);

        postLogin(Map.of("phone", n)).then().statusCode(202);

        assertThat(STUB.startsTo(n)).hasSize(2); // the registration and the login
        assertThat(STUB.startsTo(n).get(1).form()).containsEntry("To", "+91" + n).containsEntry("Channel", "sms");
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void aRejectedRequestNeverReachesTwilio() {
        int before = STUB.otpCalls();

        postRegister(registerBody("Ravi", "Kumar", "12345")).then().statusCode(400);

        assertThat(STUB.otpCalls()).isEqualTo(before);
    }

    @Test
    @Tag("AC-2")
    void approvedCheckRegistersTheUserAndTwilioReceivesNumberAndCode() {
        String n = freshPhone();
        String challenge = challengeFor(n);

        Response verified = verify(challenge, "482915");

        verified.then().statusCode(201);
        assertThat(STUB.checksTo(n)).hasSize(1);
        TwilioStub.Req check = STUB.checksTo(n).get(0);
        assertThat(check.path()).isEqualTo("/v2/Services/" + TwilioStub.SERVICE_SID + "/VerificationCheck");
        assertThat(check.auth()).isEqualTo(TwilioStub.EXPECTED_AUTH);
        assertThat(check.form()).containsEntry("To", "+91" + n).containsEntry("Code", "482915");
    }

    @Test
    @Tag("AC-2")
    void approvedCheckForAKnownNumberIs200() {
        String n = freshPhone();
        verify(challengeFor(n), "111222").then().statusCode(201);
        sleepMillis(300);

        verify(challengeFor(n), "333444").then().statusCode(200);

        assertThat(STUB.checksTo(n)).hasSize(2);
    }

    @Test
    @Tag("AC-2")
    void approvedLoginCheckIs200() {
        String n = freshPhone();
        verify(challengeFor(n), "111222").then().statusCode(201);
        sleepMillis(300);
        String login = requestLogin(n);

        loginVerify(login, "555666").then().statusCode(200);

        assertThat(STUB.checksTo(n).get(STUB.checksTo(n).size() - 1).form()).containsEntry("Code", "555666");
    }

    @Test
    @Tag("AC-3")
    void pendingMeansWrongCodeWithTwoAttemptsLeft() {
        String n = freshPhone();
        String challenge = challengeFor(n);
        STUB.check = r -> TwilioStub.PENDING;

        verify(challenge, "000000")
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(2));
    }

    @Test
    @Tag("AC-4")
    void twilio404MeansTheCodeIsExpired() {
        String n = freshPhone();
        String challenge = challengeFor(n);
        STUB.check = r -> TwilioStub.NOT_FOUND;

        verify(challenge, "123456")
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-7")
    void twilioMaxCheckAttemptsLockOnACheckIsRateLimitedWithRetryAfter600() {
        String n = freshPhone();
        String challenge = challengeFor(n);
        STUB.check = r -> TwilioStub.MAX_CHECK_ATTEMPTS;

        Response response = verify(challenge, "123456");

        response.then().statusCode(429).contentType("application/problem+json").body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(response.header("Retry-After")).isEqualTo("600");
    }

    @Test
    @Tag("AC-7")
    void twilioMaxSendAttemptsLockOnAStartIsRateLimitedWithRetryAfter600() {
        String n = freshPhone();
        STUB.start = r -> TwilioStub.MAX_SEND_ATTEMPTS;

        Response response = postRegister(registerBody("Ravi", "Kumar", n));

        response.then().statusCode(429).contentType("application/problem+json").body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(response.header("Retry-After")).isEqualTo("600");
    }

    @Test
    @Tag("AC-8")
    void threeWrongCodesThenTheFourthTryIsExpiredAndTwilioSawOnlyThreeChecks() {
        String n = freshPhone();
        String challenge = challengeFor(n);
        STUB.check = r -> TwilioStub.PENDING;

        verify(challenge, "000001").then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(2));
        verify(challenge, "000002").then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(1));
        verify(challenge, "000003").then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(0));
        verify(challenge, "000004").then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));

        assertThat(STUB.checksTo(n)).hasSize(3);
    }

    @Test
    @Tag("AC-15")
    void healthyStartAsksTwilioForTheServiceAndTheTwilioHealthIsUp() {
        long deadline = System.currentTimeMillis() + 15_000;
        while (STUB.healthGets().isEmpty() && System.currentTimeMillis() < deadline) {
            sleepMillis(200);
        }
        assertThat(STUB.healthGets()).isNotEmpty();
        TwilioStub.Req get = STUB.healthGets().get(0);
        assertThat(get.path()).isEqualTo("/v2/Services/" + TwilioStub.SERVICE_SID);
        assertThat(get.auth()).isEqualTo(TwilioStub.EXPECTED_AUTH);

        given().get("/actuator/health/twilio").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health/readiness").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health/liveness").then().statusCode(200).body("status", equalTo("UP"));
        postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(202);
    }

    @Test
    @Tag("AC-15")
    @Tag("EDGE")
    void theTwilioHealthGroupAnswersStatusOnly() {
        Response response = given().get("/actuator/health/twilio");

        response.then().statusCode(200);
        assertThat(response.asString().replaceAll("\\s", "")).isEqualTo("{\"status\":\"UP\"}");
    }

    @Test
    @Tag("AC-20")
    void ordinaryTwilioAnswersNeverOpenTheBreaker() {
        // 10 checks over several challenges: 3 pending, 404, lock, 404, lock, 3 pending.
        String c1 = challengeFor(freshPhone());
        STUB.check = r -> TwilioStub.PENDING;
        for (int i = 0; i < 3; i++) {
            verify(c1, "00000" + i).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));
        }
        for (int i = 0; i < 2; i++) {
            String c = challengeFor(freshPhone());
            STUB.check = r -> TwilioStub.NOT_FOUND;
            verify(c, "123456").then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
            String d = challengeFor(freshPhone());
            STUB.check = r -> TwilioStub.MAX_CHECK_ATTEMPTS;
            verify(d, "123456").then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
        }
        String c6 = challengeFor(freshPhone());
        STUB.check = r -> TwilioStub.PENDING;
        for (int i = 0; i < 3; i++) {
            verify(c6, "00000" + i).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));
        }

        String after = freshPhone();
        postRegister(registerBody("Ravi", "Kumar", after)).then().statusCode(202);
        assertThat(STUB.startsTo(after)).hasSize(1);
    }
}
