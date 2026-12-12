package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-012 AC-13: an expired access token on the first protected endpoint (ttl 2 s, clock skew 0 s). */
@Tag("FEAT-012")
class FEAT012ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        // lead decision 2026-12-12: tests must not rely on the 60 s default skew
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-13")
    void anExpiredAccessTokenIsUnauthenticated() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201).body("expiresIn", equalTo(2)); // proves the 2 s ttl applies here
        String a = registration.path("accessToken");
        String r = registration.path("refreshToken");

        // with clock-skew=0s a 2 s token is deterministically expired 3 s after issue
        sleepMillis(3000);

        logout(a, r)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-13")
    @Tag("EDGE")
    void theSameSessionWorksInsideTheTokenLifetime() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);

        logout(registration.path("accessToken"), registration.path("refreshToken"))
                .then()
                .statusCode(204);
    }
}
