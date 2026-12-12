package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * FEAT-013 AC-5 (stub answers the check with 500) and AC-6 (stub answers the start with 500). Own context so the
 * handful of failures stays below the breaker's minimum of 5 calls and cannot open it.
 */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013CheckFailsFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();
    static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    @DynamicPropertySource
    static void twilioStub(DynamicPropertyRegistry registry) {
        STUB.register(registry);
    }

    @Test
    @Tag("AC-5")
    void aFailingCheckIsOtpCheckFailedAndEachTryStaysCountedSoTheFourthIsExpired() {
        String n = freshPhone();
        String challenge = postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202).extract().path("challengeId");
        STUB.check = r -> TwilioStub.SERVER_ERROR;

        for (int i = 0; i < 3; i++) {
            Response response = verify(challenge, "12345" + i);
            response.then()
                    .statusCode(503)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("OTP_CHECK_FAILED"))
                    .body("detail", equalTo(BUSY));
            assertThat(response.header("Retry-After")).isEqualTo("120");
        }
        verify(challenge, "123459").then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));

        assertThat(STUB.checksTo(n)).hasSize(3);
    }

    @Test
    @Tag("AC-6")
    void aFailingStartIsOtpSendFailedAndStillCountsForTheResendWait() {
        String n = freshPhone();
        STUB.start = r -> TwilioStub.SERVER_ERROR;

        Response first = postRegister(registerBody("Ravi", "Kumar", n));

        first.then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_SEND_FAILED"))
                .body("detail", equalTo(BUSY));
        assertThat(first.header("Retry-After")).isEqualTo("120");

        STUB.start = r -> TwilioStub.STARTED;
        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(STUB.startsTo(n)).hasSize(1);
    }
}
