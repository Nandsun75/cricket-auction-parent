package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-016 AC-4: the old phone's access token works until it expires (ttl 5 s, clock skew 0 s). */
@Tag("FEAT-016")
class FEAT016AccessTokenFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "5s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }

    @Test
    @Tag("AC-4")
    void theOldAccessTokenWorksUntilItExpiresThenIsUnauthenticated() {
        String n = freshPhone();
        Response phone1 = registerUser("Ravi", "Kumar", n);
        phone1.then().statusCode(201).body("expiresIn", equalTo(5)); // proves the 5 s ttl applies here
        String a1 = phone1.path("accessToken");
        String r1 = phone1.path("refreshToken");
        sleepMillis(400);
        Response phone2 = loginVerify(requestLogin(n), latestCode(n));
        phone2.then().statusCode(200);
        String r2 = phone2.path("refreshToken");

        // inside A1's lifetime: A1 is still accepted, R1's session already ended
        logout(a1, r1)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());
        lookupUser(a1, freshPhone()).then().statusCode(not(401)); // another protected endpoint accepts A1 too

        sleepMillis(5500); // with clock-skew 0 s a 5 s token is expired 5 s after issue

        logout(a1, r1)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        refresh(r2).then().statusCode(200);
    }
}
