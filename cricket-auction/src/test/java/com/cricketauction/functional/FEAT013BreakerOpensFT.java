package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-17: five failing starts open the breaker (healthy start, open duration 3 s). */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013BreakerOpensFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();
    static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    @DynamicPropertySource
    static void shortTimings(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-17")
    void fiveFailedStartsOpenTheBreakerSoTheSixthRegisterAndAnyLoginAreUnavailable() {
        assertThat(TwilioStub.awaitTwilioHealth(200, 15_000)).isTrue();
        STUB.start = r -> TwilioStub.SERVER_ERROR;

        for (int i = 0; i < 5; i++) {
            Response response = postRegister(registerBody("Ravi", "Kumar", freshPhone()));
            response.then().statusCode(503).body("errorCode", equalTo("OTP_SEND_FAILED"));
            assertThat(response.header("Retry-After")).isEqualTo("120");
        }

        Response sixth = postRegister(registerBody("Ravi", "Kumar", freshPhone()));
        sixth.then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_UNAVAILABLE"))
                .body("detail", equalTo(BUSY));
        assertThat(sixth.header("Retry-After")).isEqualTo("120");

        Response login = postLogin(Map.of("phone", freshPhone()));
        login.then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE")).body("detail", equalTo(BUSY));
        assertThat(login.header("Retry-After")).isEqualTo("120");

        assertThat(STUB.starts()).hasSize(5);
    }
}
