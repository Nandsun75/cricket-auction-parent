package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-011 AC-12 (second half): the code validity shortened to 2 s (own context, short resend wait). */
@Tag("FEAT-011")
class FEAT011ShortValidityFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortValidity(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.validity", () -> "2s");
    }

    @Test
    @Tag("AC-12")
    void rightCodeAfterTheValidityHasPassedIsExpired() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(400);
        String challenge = requestLogin(n);
        String code = latestCode(n);

        sleepMillis(3000);

        loginVerify(challenge, code).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void wrongCodeAfterTheValidityIsAlsoExpiredNotInvalid() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(400);
        String challenge = requestLogin(n);
        String wrong = wrongCodeFor(latestCode(n));

        sleepMillis(3000);

        loginVerify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void rightCodeInsideTheValiditySucceeds() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(400);
        String challenge = requestLogin(n);

        loginVerify(challenge, latestCode(n)).then().statusCode(200);
    }
}
