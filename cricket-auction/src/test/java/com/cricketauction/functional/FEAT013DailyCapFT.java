package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** FEAT-013 AC-9: daily SMS cap 2 with Twilio; a failed start counts. Own database (the cap counts per 24 h). */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013DailyCapFT extends FunctionalTestSupport {

    static final TwilioStub STUB = TwilioStub.start();
    private static final PostgreSQLContainer OWN_DB = new PostgreSQLContainer("postgres:18-alpine");

    static {
        OWN_DB.start();
    }

    @DynamicPropertySource
    static void lowCapOnItsOwnDatabase(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add("spring.datasource.url", OWN_DB::getJdbcUrl);
        registry.add("spring.datasource.username", OWN_DB::getUsername);
        registry.add("spring.datasource.password", OWN_DB::getPassword);
        registry.add("app.security.otp.per-ip.hourly", () -> "100000");
        registry.add("app.security.otp.daily-sms-cap", () -> "2");
    }

    @Test
    @Tag("AC-9")
    void thirdNumberIsUnavailableWithoutRetryAfterAndTwilioSeesNoThirdStart() {
        String first = freshPhone();
        String second = freshPhone();
        String third = freshPhone();
        postRegister(registerBody("Ravi", "Kumar", first)).then().statusCode(202);
        STUB.start = r -> TwilioStub.SERVER_ERROR;
        postRegister(registerBody("Ravi", "Kumar", second)).then().statusCode(503).body("errorCode", equalTo("OTP_SEND_FAILED"));
        STUB.start = r -> TwilioStub.STARTED;

        Response response = postRegister(registerBody("Ravi", "Kumar", third));

        response.then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_UNAVAILABLE"))
                .body("detail", endsWith("Please try again later."));
        assertThat(response.header("Retry-After")).isNull();
        assertThat(STUB.startsTo(third)).isEmpty();
        assertThat(STUB.starts()).hasSize(2);
    }
}
