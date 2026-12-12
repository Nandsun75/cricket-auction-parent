package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-001 AC-26 (c): an expired access token is ignored on the public auth endpoints (token lifetime 1 s). */
@Tag("FEAT-001")
class FEAT001ExpiredTokenFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortTokenLifetime(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "1s");
    }

    @Test
    @Tag("AC-26")
    void expiredAccessTokenIsIgnoredOnRegisterAndVerify() {
        String otherPhone = freshPhone();
        String expired = verify(requestCode(otherPhone), latestCode(otherPhone)).path("accessToken");
        sleepMillis(2500);
        String phone = freshPhone();

        String challenge = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + expired)
                .body(registerBody("Ravi", "Kumar", phone))
                .post(REGISTER)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + expired)
                .body(Map.of("challengeId", challenge, "code", latestCode(phone)))
                .post(VERIFY)
                .then()
                .statusCode(201)
                .body("firstName", equalTo("Ravi"))
                .body("expiresIn", equalTo(1));
        assertThat(expired).isNotBlank();
    }
}
