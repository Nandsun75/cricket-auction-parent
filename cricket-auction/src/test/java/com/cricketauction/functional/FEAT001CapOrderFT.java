package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** FEAT-001 AC-25 (BR-22): the daily SMS cap is checked last. Cap 2, own PostgreSQL container. */
@Tag("FEAT-001")
class FEAT001CapOrderFT extends FunctionalTestSupport {

    private static final PostgreSQLContainer OWN_DB = new PostgreSQLContainer("postgres:18-alpine");

    static {
        OWN_DB.start();
    }

    @DynamicPropertySource
    static void lowCapOnItsOwnDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", OWN_DB::getJdbcUrl);
        registry.add("spring.datasource.username", OWN_DB::getUsername);
        registry.add("spring.datasource.password", OWN_DB::getPassword);
        registry.add("app.security.otp.per-ip.hourly", () -> "100000");
        registry.add("app.security.otp.daily-sms-cap", () -> "2");
    }

    @Test
    @Tag("AC-25")
    void invalidAndRateLimitedRequestsAreRefusedBeforeTheCapIsConsulted() {
        String a = freshPhone();
        requestCode(a);
        requestCode(freshPhone());
        long before = outboxLineCount();

        postRegister(registerBody("Ravi", "Kumar", "+919876543210"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        Response again = postRegister(registerBody("Ravi", "Kumar", a));
        again.then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(Long.parseLong(again.header("Retry-After"))).isBetween(1L, 30L);

        Response third = postRegister(registerBody("Ravi", "Kumar", freshPhone()));
        third.then()
                .statusCode(503)
                .body("errorCode", equalTo("OTP_UNAVAILABLE"))
                .body("detail", endsWith("Please try again later."));
        assertThat(third.header("Retry-After")).isNull();
        assertThat(outboxLineCount()).isEqualTo(before);
    }
}
