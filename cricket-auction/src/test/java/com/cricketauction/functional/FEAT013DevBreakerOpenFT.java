package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-21 (first part): dev context, health GET failing (breaker open); test numbers bypass the breaker. */
@Tag("FEAT-013")
@ActiveProfiles(profiles = "dev", inheritProfiles = false)
@TestPropertySource(properties = {"app.sms.provider=twilio-verify", "app.sms.fake.outbox-file="})
class FEAT013DevBreakerOpenFT extends FunctionalTestBase {

    static final String CODE = "246810";
    static final String T1 = "9000040001";
    static final String T2 = "9000040002";
    static final TwilioStub STUB = TwilioStub.start();

    static {
        STUB.health = r -> TwilioStub.SERVER_ERROR;
    }

    @DynamicPropertySource
    static void devContext(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add("app.security.otp.test-numbers", () -> T1 + "," + T2);
        registry.add("app.security.otp.test-code", () -> CODE);
        registry.add(TwilioStub.KEY_OPEN_DURATION, () -> "3s");
        registry.add(TwilioStub.KEY_HEALTH_LIMIT, () -> "2s");
    }

    @Test
    @Tag("AC-21")
    void testNumbersBypassTheOpenBreakerButRealNumbersAreUnavailable() {
        assertThat(TwilioStub.awaitTwilioHealth(503, 15_000)).isTrue();

        String challenge = postRegister(registerBody("Test", "Number", T1)).then().statusCode(202).extract().path("challengeId");
        verify(challenge, CODE).then().statusCode(201);

        String real = freshPhone();
        postRegister(registerBody("Ravi", "Kumar", real)).then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE"));
        assertThat(STUB.startsTo(real)).isEmpty();
        assertThat(STUB.otpCalls()).isZero();
    }
}
