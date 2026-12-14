package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-022 AC-6 & AC-9: an expired access token on GET /api/v1/users/lookup returns 401 UNAUTHENTICATED
 * (ttl 2 s, clock skew 0 s), including when the phone query param is invalid.
 */
@Tag("FEAT-022")
class FEAT022ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-6")
    void expiredAccessTokenIsUnauthenticated() {
        String phoneR = freshPhone();
        registerUser("Ravi", "Kumar", phoneR).then().statusCode(201);

        Response caller = registerUser("Asha", "Rao", freshPhone());
        caller.then().statusCode(201).body("expiresIn", equalTo(2));
        String accessToken = caller.path("accessToken");

        // Works inside lifetime
        lookupUser(accessToken, phoneR)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));

        // With clock-skew=0s, a 2 s token is deterministically expired 3 s after issue
        sleepMillis(3000);

        lookupUser(accessToken, phoneR)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-6")
    @Tag("AC-9")
    void expiredAccessTokenWithInvalidPhoneReturns401Not400() {
        Response caller = registerUser("Asha", "Rao", freshPhone());
        caller.then().statusCode(201).body("expiresIn", equalTo(2));
        String accessToken = caller.path("accessToken");

        sleepMillis(3000);

        lookupUser(accessToken, "abc")
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }
}
