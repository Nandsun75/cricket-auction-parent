package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-16 (re-check context): background health GET every 2 s while the breaker is not closed. */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013HealthRecoveryFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();

    static {
        STUB.health = r -> TwilioStub.SERVER_ERROR;
    }

    @DynamicPropertySource
    static void shortTimings(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add(TwilioStub.KEY_RECHECK, () -> "2s");
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-16")
    void degradedStaysWhileTheStubFailsThenReturnsToUpWithoutAnyOtpRequest() {
        assertThat(TwilioStub.awaitTwilioHealth(503, 15_000)).isTrue();

        sleepMillis(6000); // three re-check intervals with the stub still failing
        given().get("/actuator/health/twilio").then().statusCode(503).body("status", equalTo("DEGRADED"));
        assertThat(STUB.healthGets().size()).isGreaterThanOrEqualTo(2); // the repeated health GETs

        STUB.health = r -> TwilioStub.SERVICE_OK;
        assertThat(TwilioStub.awaitTwilioHealth(200, 8_000)).as("UP within one re-check interval (plus slack)").isTrue();
        given().get("/actuator/health/twilio").then().statusCode(200).body("status", equalTo("UP"));
        assertThat(STUB.otpCalls()).isZero(); // recovered with no OTP request at all

        String n = freshPhone();
        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202);
        assertThat(STUB.startsTo(n)).hasSize(1);
    }
}
