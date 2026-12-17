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

/** FEAT-013 AC-16 (second context): the startup health GET does not answer within the shortened limit (2 s). */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013HangingHealthCheckFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();

    static {
        STUB.health = r -> TwilioStub.SERVICE_OK.after(60_000);
    }

    @DynamicPropertySource
    static void shortTimings(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-16")
    void aHealthCheckThatDoesNotAnswerInTimeDegradesTwilioAndOtpIsRefused() {
        assertThat(TwilioStub.awaitTwilioHealth(503, 20_000)).isTrue();
        given().get("/actuator/health/twilio").then().statusCode(503).body("status", equalTo("DEGRADED"));
        given().get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health/readiness").then().statusCode(200).body("status", equalTo("UP"));
        given().get("/actuator/health/liveness").then().statusCode(200).body("status", equalTo("UP"));

        String n = freshPhone();
        Response refused = postRegister(registerBody("Ravi", "Kumar", n));

        refused.then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE"));
        assertThat(refused.header("Retry-After")).isEqualTo("120");
        assertThat(STUB.startsTo(n)).isEmpty();
    }
}
