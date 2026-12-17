package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * FEAT-011 AC-16 (BR-12): the global daily SMS cap lowered to 2 and reached; it is the last check, so
 * invalid phones still get 400, unregistered numbers 404, and only an otherwise-valid login gets the
 * 503. Own PostgreSQL container (fresh database) to be independent of the other test classes.
 */
@Tag("FEAT-011")
class FEAT011DailyCapFT extends FunctionalTestSupport {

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
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    @Test
    @Tag("AC-16")
    void whenTheCapIsReachedEarlierChecksStillApplyAndOnlyAValidLoginGets503() {
        // code 1: N registers (and verifies); code 2: an unregistered number burns the cap
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(400);
        requestCode(freshPhone()); // code 2: the daily cap of 2 is now reached

        // BR-12: the cap is the last check
        postLogin(Map.of("phone", "+919876543210"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));

        postLogin(Map.of("phone", freshPhone()))
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("PHONE_NOT_REGISTERED"));

        // N is registered and outside its resend wait: this request passes everything but the cap
        Response capped = postLogin(Map.of("phone", n));

        capped.then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_UNAVAILABLE"))
                .body("detail", endsWith("Please try again later."))
                .body("requestId", notNullValue());
        assertThat(capped.header("Retry-After")).isNull();
        assertThat(codesFor(n)).hasSize(1); // no login code issued
    }
}
