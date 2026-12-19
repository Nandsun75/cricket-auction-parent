package com.cricketauction.functional;

import static com.cricketauction.functional.GuestTestHelper.GUEST;
import static com.cricketauction.functional.GuestTestHelper.guestBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-029 BR-2 / AC-5 / AC-8 (Q65, Q66): the guest limit stays at its default of 5 a day, the client IP comes from
 * X-Forwarded-For, and refused requests (400) do not count. Every test uses its own IP, so counts are independent.
 */
@Tag("FEAT-029")
class FEAT029GuestIpLimitFT extends FunctionalTestSupport {

    @DynamicPropertySource
    static void defaultGuestLimit(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.security.otp.per-ip.hourly", () -> "100000");
        registry.add("app.security.otp.daily-sms-cap", () -> "100000");
    }

    private static Response guestFrom(String ip, Object body) {
        return given().contentType(ContentType.JSON).header("X-Forwarded-For", ip).body(body).post(GUEST);
    }

    private static void createSessions(String ip, int n) {
        for (int i = 1; i <= n; i++) {
            Response r = guestFrom(ip, Map.of("firstName", "Ravi"));
            assertThat(r.statusCode()).as("session %d from %s: %s", i, ip, r.asString()).isEqualTo(201);
        }
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-2")
    void refusedValidationFailuresDoNotUseUpTheFiveSessionsOfAnIp() {
        String ip = "198.51.100.21";
        assertProblem(guestFrom(ip, Map.of()), 400, "VALIDATION_FAILED");
        assertProblem(guestFrom(ip, guestBody("Sai Kiran", null)), 400, "VALIDATION_FAILED");
        assertProblem(guestFrom(ip, guestBody(letters(101), null)), 400, "VALIDATION_FAILED");
        assertProblem(guestFrom(ip, guestBody("  ", null)), 400, "VALIDATION_FAILED");

        createSessions(ip, 5);

        assertProblem(guestFrom(ip, Map.of("firstName", "Ravi")), 429, "GUEST_RATE_LIMITED");
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void theLimitIsPerIpAddressTakenFromXForwardedFor() {
        String exhausted = "198.51.100.22";
        createSessions(exhausted, 5);
        assertProblem(guestFrom(exhausted, Map.of("firstName", "Ravi")), 429, "GUEST_RATE_LIMITED");

        createSessions("198.51.100.23", 5);
        assertProblem(guestFrom(exhausted, Map.of("firstName", "Ravi")), 429, "GUEST_RATE_LIMITED");
    }
}
