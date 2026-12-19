package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-016 AC-5 (after the grace) and AC-10: reuse grace shortened to 1 s. */
@Tag("FEAT-016")
class FEAT016ReuseFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortGrace(DynamicPropertyRegistry registry) {
        registry.add("app.security.refresh.reuse-grace", () -> "1s");
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }

    private static Response loginOnAnotherPhone(String phone) {
        sleepMillis(400);
        Response response = loginVerify(requestLogin(phone), latestCode(phone));
        response.then().statusCode(200);
        return response;
    }

    private static void assertInvalid(Response response) {
        response.then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-10")
    void reuseAfterTheGraceKeepsInvalidRefreshTokenAndEndsTheSession() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");

        sleepMillis(2000); // past the 1 s grace

        assertInvalid(refresh(r1));
        assertInvalid(refresh(r2));
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void aSessionEndedByReuseIsNotRelabelledByALaterLogin() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        sleepMillis(2000);
        assertInvalid(refresh(r1)); // reuse ends the session

        String r3 = loginOnAnotherPhone(n).path("refreshToken");

        assertInvalid(refresh(r1));
        assertInvalid(refresh(r2));
        refresh(r3).then().statusCode(200);
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aReplacedSessionStaysReplacedAfterTheGracePeriodForTheCurrentAndPreviousToken() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        String r1b = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        sleepMillis(2000); // past the 1 s grace

        refresh(r1).then().statusCode(401).body("errorCode", equalTo("SESSION_REPLACED"));
        refresh(r1b).then().statusCode(401).body("errorCode", equalTo("SESSION_REPLACED"));
        refresh(r2).then().statusCode(200);
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aReplacedSessionWhoseTokenWasUsedInsideTheGraceIsStillReplaced() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        refresh(r1).then().statusCode(200); // R1 -> R1'

        loginOnAnotherPhone(n);

        // the grace never revives a replaced session: no 200 for R1, even right after the rotation
        refresh(r1).then().statusCode(401).body("errorCode", equalTo("SESSION_REPLACED"));
    }
}
