package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** FEAT-013 AC-13: profile dev, daily SMS cap 1; test numbers are outside the cap. Own database. */
@Tag("FEAT-013")
@ActiveProfiles(profiles = "dev", inheritProfiles = false)
@TestPropertySource(properties = {"app.sms.provider=twilio-verify", "app.sms.fake.outbox-file="})
class FEAT013DevCapFT extends FunctionalTestSupport {

    static final String CODE = "246810";
    static final String T2 = "9000020002";
    static final String T3 = "9000020003";
    static final TwilioStub STUB = TwilioStub.start();
    private static final PostgreSQLContainer OWN_DB = new PostgreSQLContainer("postgres:18-alpine");

    static {
        OWN_DB.start();
    }

    @DynamicPropertySource
    static void devContextWithCapOne(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add("spring.datasource.url", OWN_DB::getJdbcUrl);
        registry.add("spring.datasource.username", OWN_DB::getUsername);
        registry.add("spring.datasource.password", OWN_DB::getPassword);
        registry.add("app.security.otp.per-ip.hourly", () -> "100000");
        registry.add("app.security.otp.daily-sms-cap", () -> "1");
        registry.add("app.security.otp.test-numbers", () -> T2 + "," + T3);
        registry.add("app.security.otp.test-code", () -> CODE);
    }

    @Test
    @Tag("AC-13")
    void realNumbersHitTheCapButTestNumbersDoNot() {
        String n1 = freshPhone();
        String n2 = freshPhone();
        postRegister(registerBody("Ravi", "Kumar", n1)).then().statusCode(202);
        assertThat(STUB.startsTo(n1)).hasSize(1);

        postRegister(registerBody("Ravi", "Kumar", n2)).then().statusCode(503).body("errorCode", equalTo("OTP_UNAVAILABLE"));
        assertThat(STUB.startsTo(n2)).isEmpty();

        postRegister(registerBody("Test", "Number", T2)).then().statusCode(202);
        verify(postRegister(registerBody("Test", "Number", T3)).then().statusCode(202).extract().path("challengeId"), CODE)
                .then()
                .statusCode(201);
    }
}
