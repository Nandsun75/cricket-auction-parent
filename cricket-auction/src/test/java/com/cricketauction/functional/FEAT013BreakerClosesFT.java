package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-19: after the open duration three trial calls succeed, the breaker closes, traffic flows again. */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013BreakerClosesFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();

    @DynamicPropertySource
    static void shortTimings(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-19")
    void threeTrialCallsAndThenNormalTrafficAreServedAfterTheOpenDuration() {
        assertThat(TwilioStub.awaitTwilioHealth(200, 15_000)).isTrue();
        STUB.start = r -> TwilioStub.SERVER_ERROR;
        for (int i = 0; i < 5; i++) {
            postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(503);
        }
        postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(503);
        STUB.start = r -> TwilioStub.STARTED;
        sleepMillis(3500);

        for (int i = 0; i < 3; i++) {
            String n = freshPhone();
            postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202);
            assertThat(STUB.startsTo(n)).hasSize(1);
        }
        for (int i = 0; i < 4; i++) {
            String n = freshPhone();
            postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(202);
            assertThat(STUB.startsTo(n)).hasSize(1);
        }
        assertThat(TwilioStub.awaitTwilioHealth(200, 5_000)).as("breaker closed, health UP").isTrue();
    }
}
