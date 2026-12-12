package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-011 AC-17 (expired-token half): an expired access token in the Authorization header changes
 * nothing on /login or /login/verify. Token lifetime shortened to 1 s; short resend wait so the
 * logged-in number can request a login challenge.
 */
@Tag("FEAT-011")
class FEAT011ExpiredTokenFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortTokenLifetimeAndResendWait(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "1s");
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    @Test
    @Tag("AC-17")
    void anExpiredAccessTokenIsIgnoredByLoginAndLoginVerify() {
        String other = freshPhone();
        String expired = verify(requestCode(other), latestCode(other)).path("accessToken");
        sleepMillis(2500); // the token's own 1 s lifetime is over
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(400);

        String challenge = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + expired)
                .body(Map.of("phone", n))
                .post(LOGIN)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        Response verified = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + expired)
                .body(Map.of("challengeId", challenge, "code", latestCode(n)))
                .post(LOGIN_VERIFY);

        verified.then().statusCode(200).body("firstName", equalTo("Ravi")).body("tokenType", equalTo("Bearer"));
        Claims payload = jwtPayload(verified.path("accessToken").toString());
        assertThat(payload.num("exp") - payload.num("iat")).isEqualTo(1); // this context's lifetime, not 900
        assertThat(payload.str("sub")).isNotBlank();
    }
}
