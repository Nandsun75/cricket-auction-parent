package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-001 AC-12: code validity shortened to 2 s (own context). */
@Tag("FEAT-001")
class FEAT001ShortValidityFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortValidity(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.validity", () -> "2s");
    }

    @Test
    @Tag("AC-12")
    void rightCodeAfterTheValidityHasPassedIsExpired() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String code = latestCode(phone);

        sleepMillis(3000);

        verify(challenge, code).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void rightCodeInsideTheValiditySucceeds() {
        String phone = freshPhone();
        String challenge = requestCode(phone);

        verify(challenge, latestCode(phone)).then().statusCode(201);
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void wrongCodeAfterTheValidityIsAlsoExpiredNotInvalid() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String wrong = wrongCodeFor(latestCode(phone));

        sleepMillis(3000);

        verify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }
}
