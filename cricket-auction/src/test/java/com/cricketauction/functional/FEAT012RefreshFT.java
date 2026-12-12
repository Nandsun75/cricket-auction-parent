package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** FEAT-012: POST /api/v1/auth/refresh, default configuration (60 s grace, 15 min access token). */
@Tag("FEAT-012")
class FEAT012RefreshFT extends FunctionalTestBase {

    private static String refreshTokenOf(Response session) {
        return session.path("refreshToken");
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void refreshReturnsFreshTokensWithoutNames() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);
        String sub = jwtPayload(registration.path("accessToken").toString()).str("sub");

        Response response = refresh(r1);

        response.then()
                .statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(900))
                .body("accessToken", notNullValue())
                .body("refreshToken", notNullValue());
        assertThat(response.asString()).doesNotContain("firstName").doesNotContain("lastName");
        Claims payload = jwtPayload(response.path("accessToken").toString());
        assertThat(payload.str("sub")).isEqualTo(sub);
        assertThat(payload.list("roles")).containsExactly("AUCTIONEER");
        assertThat(payload.has("city")).isFalse();
        assertThat(payload.num("exp") - payload.num("iat")).isEqualTo(900);
        assertThat((String) response.path("refreshToken")).isNotEqualTo(r1).isNotBlank();
    }

    @Test
    @Tag("AC-1")
    void aCityFieldIsIgnoredAndNoCityClaimIsIssued() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);
        Map<String, Object> body = new HashMap<>();
        body.put("refreshToken", r1);
        body.put("city", "Mumbai");

        Response response = postRefresh(body);

        response.then().statusCode(200).body("tokenType", equalTo("Bearer"));
        assertThat(jwtPayload(response.path("accessToken").toString()).has("city")).isFalse();
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void refreshNeedsNoAuthorizationHeaderAndIsProblemJsonOnFailure() {
        // AC-1 states "no Authorization header"; the 401 shape comes from RFC 7807
        String unknown = randomToken(43);

        Response response = refresh(unknown);

        response.then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    void theRotationChainContinues() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        assertThat(r2).isNotEqualTo(r1);

        Response chain = refresh(r2);

        chain.then().statusCode(200).body("tokenType", equalTo("Bearer"));
        String r3 = chain.path("refreshToken");
        assertThat(r3).isNotEqualTo(r1).isNotEqualTo(r2);
    }

    // ------------------------------------------------------------------ AC-3 (grace, default 60 s)

    @Test
    @Tag("AC-3")
    void theReplacedTokenWorksOnceMoreWithinTheGracePeriod() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");

        Response grace = refresh(r1);

        grace.then().statusCode(200).body("tokenType", equalTo("Bearer"));
        String r2b = grace.path("refreshToken");
        assertThat(r2b).isNotEqualTo(r1).isNotEqualTo(r2);

        refresh(r2b).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-15 (grace once only)

    @Test
    @Tag("AC-15")
    void aThirdUseOfTheReplacedTokenEndsTheSession() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);
        refresh(r1).then().statusCode(200); // R1 -> R2
        String r2b = refresh(r1).then().statusCode(200).extract().path("refreshToken"); // grace use

        refresh(r1) // third use, still within the 60 s grace
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());

        refresh(r2b).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
    }

    // ------------------------------------------------------------------ AC-16 (R2 matches nothing)

    @Test
    @Tag("AC-16")
    void theFirstRotationTokenMatchesNothingButNothingIsRevoked() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        String r2b = refresh(r1).then().statusCode(200).extract().path("refreshToken"); // grace use

        refresh(r2).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));

        refresh(r2b).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void unknownAndMalformedTokensAreInvalidRefreshTokens() {
        refresh(randomToken(43)).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
        refresh("abc").then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
    }

    @ParameterizedTest
    @Tag("AC-6")
    @ValueSource(strings = {"", "   ", "\t"})
    void missingOrBlankRefreshTokenIsAValidationError(String blank) {
        Map<String, Object> body = new HashMap<>();
        body.put("refreshToken", blank);

        postRefresh(body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("refreshToken"));
    }

    @Test
    @Tag("AC-6")
    void missingRefreshTokenIsAValidationError() {
        postRefresh(Map.of())
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"));
    }

    // ------------------------------------------------------------------ EDGE

    @Test
    @Tag("EDGE")
    void theRefreshResponseNeverEchoesTheUsedToken() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);

        Response response = refresh(r1);

        response.then().statusCode(200);
        assertThat(response.asString()).doesNotContain(r1);
    }

    @Test
    @Tag("EDGE")
    void anUnknownTokenDoesNotEndAnyoneSession() {
        // a garbage token must be a plain 401: the account's real session keeps working
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = refreshTokenOf(registration);

        refresh(randomToken(43)).then().statusCode(401);

        refresh(r1).then().statusCode(200);
    }

    private static String randomToken(int length) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }
}
