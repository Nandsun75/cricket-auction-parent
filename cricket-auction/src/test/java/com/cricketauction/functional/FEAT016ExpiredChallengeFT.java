package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-016 AC-3 (second half): a challenge that expires unused never signs the session out (validity 2 s). */
@Tag("FEAT-016")
class FEAT016ExpiredChallengeFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortValidity(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.validity", () -> "2s");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }

    @Test
    @Tag("AC-3")
    void anExpiredLoginChallengeAndAWrongCodeLeaveTheSessionAlone() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        sleepMillis(400);

        String wrongOne = requestLogin(n); // 202, then a wrong code: 401 INVALID_OTP
        loginVerify(wrongOne, wrongCodeFor(latestCode(n))).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));
        sleepMillis(400);
        String expired = requestLogin(n); // a second challenge that expires unused
        String code = latestCode(n);
        sleepMillis(3000);
        loginVerify(expired, code).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));

        refresh(r1).then().statusCode(200);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void anExpiredRegisterChallengeOfAKnownNumberLeavesTheSessionAlone() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        sleepMillis(400);

        String challenge = requestCode("Ravi", "Kumar", n);
        String code = latestCode(n);
        sleepMillis(3000);
        verify(challenge, code).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));

        refresh(r1).then().statusCode(200);
    }
}
