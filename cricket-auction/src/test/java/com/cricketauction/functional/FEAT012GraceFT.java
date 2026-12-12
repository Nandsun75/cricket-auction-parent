package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-012 AC-4: reuse after the grace period ends that session only (grace shortened to 1 s). */
@Tag("FEAT-012")
class FEAT012GraceFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortGrace(DynamicPropertyRegistry registry) {
        registry.add("app.security.refresh.reuse-grace", () -> "1s");
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    @Test
    @Tag("AC-4")
    void reuseAfterTheGraceEndsTheSessionButNotTheOthers() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        sleepMillis(400);
        Response second = secondSession(n); // another phone of the same user
        second.then().statusCode(200);
        String s1 = second.path("refreshToken");

        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");

        sleepMillis(2000); // past the 1 s grace

        refresh(r1).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
        refresh(r2).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));

        refresh(s1).then().statusCode(200);
    }

    @Test
    @Tag("AC-20")
    void logoutWithTheReplacedTokenAfterTheGraceIsRefusedAndRevolkesNothing() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String a = registration.path("accessToken");
        String r1 = registration.path("refreshToken");

        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");

        sleepMillis(2000); // past the 1 s grace

        logout(a, r1)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));

        refresh(r2).then().statusCode(200); // no reuse detection on /logout: nothing revoked
    }
}
