package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * FEAT-013 AC-10, AC-11, AC-12 in a context with profile dev, test numbers and test code 246810. Every test uses
 * its own test number (the 30 s resend wait and the three-try limit apply to test numbers too).
 */
@Tag("FEAT-013")
@ActiveProfiles(profiles = "dev", inheritProfiles = false)
@TestPropertySource(properties = {"app.sms.provider=twilio-verify", "app.sms.fake.outbox-file="})
class FEAT013DevTestNumbersFT extends FunctionalTestBase {

    static final String CODE = "246810";
    static final String[] T = {"9000010001", "9000010002", "9000010003", "9000010004", "9000010005", "9000010006", "9000010007", "9000010008"};
    static final TwilioStub STUB = TwilioStub.start();

    @DynamicPropertySource
    static void devContext(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add("app.security.otp.test-numbers", () -> String.join(",", T));
        registry.add("app.security.otp.test-code", () -> CODE);
        registry.add("app.security.otp.resend-wait", () -> "3s"); // shortened from 30 s so AC-11 can log in after registering
    }

    @BeforeEach
    void healthyStub() {
        STUB.defaults();
    }

    private static String challengeFor(String phone) {
        return postRegister(registerBody("Test", "Number", phone)).then().statusCode(202).extract().path("challengeId");
    }

    @Test
    @Tag("AC-10")
    void testNumberRegistersWithTheFixedCodeAndTwilioIsNeverCalled() {
        int before = STUB.otpCalls();
        String challenge = challengeFor(T[0]);

        Response verified = verify(challenge, CODE);

        verified.then().statusCode(201);
        assertThat(STUB.otpCalls()).isEqualTo(before);
        assertThat(STUB.startsTo(T[0])).isEmpty();
        assertThat(STUB.checksTo(T[0])).isEmpty();
    }

    @Test
    @Tag("AC-10")
    void aWrongCodeForATestNumberIsInvalidOtpWithTwoAttemptsLeft() {
        int before = STUB.otpCalls();
        String challenge = challengeFor(T[1]);

        verify(challenge, "111111")
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(2));

        assertThat(STUB.otpCalls()).isEqualTo(before);
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void aWrongCodeThenTheRightCodeStillSucceeds() {
        String challenge = challengeFor(T[2]);

        verify(challenge, "111111").then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));

        verify(challenge, CODE).then().statusCode(201);
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void theTryLimitAppliesToTestNumbersSoTheFourthTryIsExpired() {
        String challenge = challengeFor(T[3]);

        verify(challenge, "111111").then().statusCode(401).body("attemptsLeft", equalTo(2));
        verify(challenge, "111112").then().statusCode(401).body("attemptsLeft", equalTo(1));
        verify(challenge, "111113").then().statusCode(401).body("attemptsLeft", equalTo(0));
        verify(challenge, CODE).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-11")
    void testNumberLoginNeedsAnAccountThenWorksWithTheFixedCodeAndTwilioIsNeverCalled() {
        int before = STUB.otpCalls();

        postLogin(Map.of("phone", T[4])).then().statusCode(404).body("errorCode", equalTo("PHONE_NOT_REGISTERED"));
        verify(challengeFor(T[4]), CODE).then().statusCode(201);
        sleepMillis(3300); // the resend wait (shortened to 3 s) is per number across register and login
        String login = postLogin(Map.of("phone", T[4])).then().statusCode(202).extract().path("challengeId");
        loginVerify(login, CODE).then().statusCode(200);

        assertThat(STUB.otpCalls()).isEqualTo(before);
    }

    @Test
    @Tag("AC-12")
    void theResendWaitAppliesToTestNumbers() {
        challengeFor(T[5]);

        Response again = postRegister(registerBody("Test", "Number", T[5]));

        again.then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void aNumberOutsideTheTestListStillGoesToTwilioWhileRealSmsIsOn() {
        String n = freshPhone();

        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202);

        assertThat(STUB.startsTo(n)).hasSize(1);
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void aTestNumberIsValidatedLikeAnyOther() {
        postRegister(registerBody("", "Number", T[6])).then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));
    }
}
