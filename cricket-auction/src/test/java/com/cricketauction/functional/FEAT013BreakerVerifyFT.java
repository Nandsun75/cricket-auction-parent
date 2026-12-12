package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-18: a verify while the breaker is open is refused, uses no try, and works after the open duration. */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013BreakerVerifyFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();
    static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    @DynamicPropertySource
    static void shortTimings(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-18")
    void verifyIsRefusedWhileOpenWithoutUsingATryAndWorksAfterTheOpenDuration() {
        assertThat(TwilioStub.awaitTwilioHealth(200, 15_000)).isTrue();
        String n = freshPhone();
        String challenge = postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202).extract().path("challengeId");
        STUB.start = r -> TwilioStub.SERVER_ERROR;
        for (int i = 0; i < 5; i++) {
            postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(503);
        }
        postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE"));

        Response refused = verify(challenge, "123456");

        refused.then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE")).body("detail", equalTo(BUSY));
        assertThat(refused.header("Retry-After")).isEqualTo("120");
        assertThat(STUB.checksTo(n)).isEmpty();

        sleepMillis(3500);
        STUB.check = r -> TwilioStub.PENDING;

        verify(challenge, "123456").then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(2));
        assertThat(STUB.checksTo(n)).hasSize(1);
    }
}
