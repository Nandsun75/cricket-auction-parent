package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-5 and AC-6, the "delays more than 5 s" variants (the adapter's per-call timeout). */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013SlowTwilioFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();
    static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    @DynamicPropertySource
    static void twilioStub(DynamicPropertyRegistry registry) {
        STUB.register(registry);
    }

    @Test
    @Tag("AC-5")
    void aCheckThatTakesMoreThanFiveSecondsIsOtpCheckFailed() {
        String n = freshPhone();
        String challenge = postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202).extract().path("challengeId");
        STUB.check = r -> TwilioStub.APPROVED.after(7000);

        long t0 = System.currentTimeMillis();
        Response response = verify(challenge, "123456");
        long took = System.currentTimeMillis() - t0;

        response.then().statusCode(503).body("errorCode", equalTo("OTP_CHECK_FAILED")).body("detail", equalTo(BUSY));
        assertThat(response.header("Retry-After")).isEqualTo("120");
        assertThat(took).isLessThan(6800);
    }

    @Test
    @Tag("AC-6")
    void aStartThatTakesMoreThanFiveSecondsIsOtpSendFailedAndCountsForTheResendWait() {
        String n = freshPhone();
        STUB.start = r -> TwilioStub.STARTED.after(7000);

        long t0 = System.currentTimeMillis();
        Response response = postRegister(registerBody("Ravi", "Kumar", n));
        long took = System.currentTimeMillis() - t0;

        response.then().statusCode(503).body("errorCode", equalTo("OTP_SEND_FAILED")).body("detail", equalTo(BUSY));
        assertThat(response.header("Retry-After")).isEqualTo("120");
        assertThat(took).isLessThan(6800);
        STUB.start = r -> TwilioStub.STARTED;
        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
    }
}
