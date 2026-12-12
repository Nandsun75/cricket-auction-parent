package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-001 AC-17 (daily half): short resend wait and the hourly limit raised, per-number daily limit 10. */
@Tag("FEAT-001")
class FEAT001DailyLimitFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void dailyLimitConfig(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "100ms");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }

    @Test
    @Tag("AC-17")
    void eleventhCodeWithinADayIsRateLimited() {
        String phone = freshPhone();
        for (int i = 1; i <= 10; i++) {
            sleepMillis(250);
            postRegister(registerBody("Ravi", "Kumar", phone)).then().statusCode(202);
        }
        assertThat(codesFor(phone)).hasSize(10);

        sleepMillis(250);
        Response eleventh = postRegister(registerBody("Ravi", "Kumar", phone));

        eleventh.then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(Long.parseLong(eleventh.header("Retry-After"))).isBetween(1L, 86400L);
        assertThat(codesFor(phone)).hasSize(10);
        postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(202);
    }
}
