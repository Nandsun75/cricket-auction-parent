package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-011 AC-9: the per-IP limit lowered to 3, client IP taken from X-Forwarded-For. The register-first
 * refusals count for it (BR-2). Short resend wait so the registered number can log in from another IP.
 */
@Tag("FEAT-011")
class FEAT011PerIpLimitFT extends FunctionalTestSupport {

    @DynamicPropertySource
    static void lowPerIpLimit(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.security.otp.daily-sms-cap", () -> "100000");
        registry.add("app.security.otp.per-ip.hourly", () -> "3");
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    /** Registers N through /register + /register/verify from its own X-Forwarded-For IP (fresh per-IP bucket). */
    private static void registerFromOwnIp(String phone, String ip) {
        String challenge = postRegister(registerBody("Ravi", "Kumar", phone), ip)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        verify(challenge, latestCode(phone)).then().statusCode(201);
    }

    @Test
    @Tag("AC-9")
    void threeRefusalsFromOneIpThenTheFourthRequestIsRateLimited() {
        String ip = "203.0.113.9";
        // a registered number, registered from its own IP (not from the limited one)
        String n = freshPhone();
        registerFromOwnIp(n, "198.51.100.1");
        sleepMillis(400);

        for (int i = 0; i < 3; i++) {
            postLogin(Map.of("phone", freshPhone()), ip)
                    .then()
                    .statusCode(404)
                    .body("errorCode", equalTo("PHONE_NOT_REGISTERED"));
        }

        Response fourth = postLogin(Map.of("phone", n), ip);

        fourth.then()
                .statusCode(429)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_RATE_LIMITED"))
                .body("requestId", notNullValue());
        assertThat(Long.parseLong(fourth.header("Retry-After"))).isGreaterThan(0L);
        assertThat(codesFor(n)).hasSize(1); // no login code issued for N from the limited IP
    }

    @Test
    @Tag("AC-9")
    void anotherIpIsNotAffected() {
        // its own limited IP: the per-IP bucket is shared across tests through the database
        String ip = "203.0.113.11";
        String n = freshPhone();
        registerFromOwnIp(n, "198.51.100.2");
        sleepMillis(400);

        for (int i = 0; i < 3; i++) {
            postLogin(Map.of("phone", freshPhone()), ip).then().statusCode(404);
        }
        postLogin(Map.of("phone", n), ip).then().statusCode(429);

        // the same registered number, from a different IP: the refusals of .11 must not block it
        Response otherIp = postLogin(Map.of("phone", n), "203.0.113.12");

        otherIp.then().statusCode(202);
        assertThat(codesFor(n)).hasSize(2);
    }

    // ------------------------------------------------------------------ BR-4 check order, from a limited IP

    @Test
    @Tag("AC-9")
    @Tag("EDGE")
    void fromALimitedIpAnUnregisteredNumberIsAlsoRateLimited() {
        // BR-4: the per-IP limit is checked before the registration check
        String ip = "203.0.113.40";
        for (int i = 0; i < 3; i++) {
            postLogin(Map.of("phone", freshPhone()), ip).then().statusCode(404);
        }

        postLogin(Map.of("phone", freshPhone()), ip)
                .then()
                .statusCode(429)
                .body("errorCode", equalTo("OTP_RATE_LIMITED"));
    }

    @Test
    @Tag("AC-9")
    @Tag("EDGE")
    void fromALimitedIpAnInvalidPhoneIsStillAValidationError() {
        // BR-4: validation comes before the per-IP limit
        String ip = "203.0.113.60";
        for (int i = 0; i < 3; i++) {
            postLogin(Map.of("phone", freshPhone()), ip).then().statusCode(404);
        }

        postLogin(Map.of("phone", "+919876543210"), ip)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }
}
