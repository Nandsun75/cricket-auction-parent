package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-001 AC-19: per-IP limit lowered to 3, client IP taken from X-Forwarded-For (BR-19). */
@Tag("FEAT-001")
class FEAT001PerIpLimitFT extends FunctionalTestSupport {

    @DynamicPropertySource
    static void lowPerIpLimit(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.security.otp.daily-sms-cap", () -> "100000");
        registry.add("app.security.otp.per-ip.hourly", () -> "3");
    }

    @Test
    @Tag("AC-19")
    void fourthRequestFromOneIpIsRateLimitedWhileAnotherIpIsNot() {
        String ip = "203.0.113.7";
        // refused with 400 before the limit: must not count
        postRegister(registerBody("Sai Kiran", "Kumar", freshPhone()), ip).then().statusCode(400);
        postRegister(registerBody("Ravi", "Kumar", "123"), ip).then().statusCode(400);
        for (int i = 0; i < 3; i++) {
            postRegister(registerBody("Ravi", "Kumar", freshPhone()), ip).then().statusCode(202);
        }
        String phone = freshPhone();

        Response fourth = postRegister(registerBody("Ravi", "Kumar", phone), ip);

        fourth.then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(Long.parseLong(fourth.header("Retry-After"))).isGreaterThan(0L);
        assertThat(codesFor(phone)).isEmpty();
        postRegister(registerBody("Ravi", "Kumar", phone), "203.0.113.8").then().statusCode(202);
    }

    @Test
    @Tag("AC-19")
    @Tag("EDGE")
    void rateLimitedRequestsDoNotCountAndKeepRefusingWithPositiveRetryAfter() {
        String ip = "203.0.113.50";
        for (int i = 0; i < 3; i++) {
            postRegister(registerBody("Ravi", "Kumar", freshPhone()), ip).then().statusCode(202);
        }

        Response a = postRegister(registerBody("Ravi", "Kumar", freshPhone()), ip);
        Response b = postRegister(registerBody("Ravi", "Kumar", freshPhone()), ip);

        a.then().statusCode(429);
        b.then().statusCode(429);
        assertThat(Long.parseLong(b.header("Retry-After"))).isGreaterThan(0L);
    }
}
