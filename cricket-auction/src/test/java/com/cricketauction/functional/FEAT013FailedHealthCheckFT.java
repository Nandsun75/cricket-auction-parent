package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-16 (first part): the startup health GET answers 500; open duration shortened to 3 s. */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013FailedHealthCheckFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();
    static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    static {
        STUB.health = r -> TwilioStub.SERVER_ERROR;
    }

    @DynamicPropertySource
    static void shortTimings(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-16")
    void failedStartupCheckDegradesTwilioOnlyAndOtpIsRefusedUntilTheOpenDurationPasses() {
        assertThat(TwilioStub.awaitTwilioHealth(503, 15_000)).isTrue();
        given().get("/actuator/health/twilio").then().statusCode(503).body("status", equalTo("DEGRADED"));
        given().get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health/readiness").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health/liveness").then().statusCode(200).body("status", equalTo("UP"));

        String n = freshPhone();
        Response refused = postRegister(registerBody("Ravi", "Kumar", n));
        refused.then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_UNAVAILABLE"))
                .body("detail", equalTo(BUSY));
        assertThat(refused.header("Retry-After")).isEqualTo("120");
        assertThat(STUB.startsTo(n)).isEmpty();

        // the other OTP endpoints are refused too (login before the registration check), Twilio untouched
        postLogin(java.util.Map.of("phone", freshPhone())).then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE"));
        assertThat(STUB.otpCalls()).isZero();

        STUB.health = r -> TwilioStub.SERVICE_OK;
        sleepMillis(3500);

        // the refused request did not count for the resend wait
        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202);
        assertThat(STUB.startsTo(n)).hasSize(1);
    }
}
