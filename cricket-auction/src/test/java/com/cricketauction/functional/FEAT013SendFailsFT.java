package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-6 (stub answers the start with 500). Own context: its failure must not mix with AC-5's in the breaker window. */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013SendFailsFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();
    static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    @DynamicPropertySource
    static void twilioStub(DynamicPropertyRegistry registry) {
        STUB.register(registry);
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
