package com.cricketauction.functional;

import static com.cricketauction.functional.GuestTestHelper.postGuest;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * FEAT-029 BR-2 / AC-5: at most 5 guest sessions per IP address per day (429 GUEST_RATE_LIMITED). The guest limit is
 * left at its default and the test runs on its own PostgreSQL container (fresh database), so no other class's guest
 * sessions count. Every request comes from the test JVM's own address and sends no X-Forwarded-For: the story does
 * not say how the client IP is determined, so "another IP is not limited" is recorded as pending, not tested.
 * This class has exactly one test, because all its requests share the one IP's daily count.
 */
@Tag("FEAT-029")
class FEAT029GuestRateLimitFT extends FunctionalTestSupport {

    private static final PostgreSQLContainer OWN_DB = new PostgreSQLContainer("postgres:18-alpine");

    static {
        OWN_DB.start();
    }

    @DynamicPropertySource
    static void defaultGuestLimitOnItsOwnDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", OWN_DB::getJdbcUrl);
        registry.add("spring.datasource.username", OWN_DB::getUsername);
        registry.add("spring.datasource.password", OWN_DB::getPassword);
        registry.add("app.security.otp.per-ip.hourly", () -> "100000");
        registry.add("app.security.otp.daily-sms-cap", () -> "100000");
    }

    @Test
    @Tag("AC-5")
    void sixthGuestSessionFromOneIpTodayIsRateLimitedAndStaysRefused() {
        for (int i = 1; i <= 5; i++) {
            Response r = postGuest(Map.of("firstName", "Ravi"));
            assertThat(r.statusCode()).as("guest session %d: %s", i, r.asString()).isEqualTo(201);
        }

        Response sixth = postGuest(Map.of("firstName", "Ravi"));

        assertProblem(sixth, 429, "GUEST_RATE_LIMITED");
        assertThat(sixth.asString()).doesNotContain("accessToken").doesNotContain("refreshToken");
        assertProblem(postGuest(Map.of("firstName", "Ravi")), 429, "GUEST_RATE_LIMITED");
    }
}
