package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * FEAT-001 AC-20: global daily SMS cap lowered to 2. The cap counts every code issued in 24 h, so this class
 * runs on its own PostgreSQL container (fresh database) to be independent of the other test classes.
 */
@Tag("FEAT-001")
class FEAT001DailyCapFT extends FunctionalTestSupport {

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
    @Tag("AC-20")
    void thirdNumberIsRefusedWhenTheDailyCapIsReached() {
        requestCode(freshPhone());
        requestCode(freshPhone());
        String third = freshPhone();

        Response response = postRegister(registerBody("Ravi", "Kumar", third));

        response.then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_UNAVAILABLE"))
                .body("detail", endsWith("Please try again later."))
                .body("requestId", notNullValue());
        assertThat(response.header("Retry-After")).isNull();
        assertThat(codesFor(third)).isEmpty();
    }
}
