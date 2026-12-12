package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-012: POST /api/v1/auth/logout (AC-8..AC-12), short resend wait for the two-session setups. */
@Tag("FEAT-012")
class FEAT012LogoutFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortResend(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    // ------------------------------------------------------------------ AC-8

    @Test
    @Tag("AC-8")
    void logoutEndsOnlyThatSession() {
        String n = freshPhone();
        Response first = registerUser("Ravi", "Kumar", n);
        first.then().statusCode(201);
        String a1 = first.path("accessToken");
        String r1 = first.path("refreshToken");
        sleepMillis(400);
        Response second = secondSession(n);
        second.then().statusCode(200);
        String r2 = second.path("refreshToken");

        Response logout = logout(a1, r1);

        logout.then().statusCode(204);
        refresh(r1).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
        refresh(r2).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-9

    @Test
    @Tag("AC-9")
    void loggingOutTheSameSessionAgainFailsButTheOtherSessionCanBeLoggedOutWithTheSameAccessToken() {
        String n = freshPhone();
        Response first = registerUser("Ravi", "Kumar", n);
        first.then().statusCode(201);
        String a1 = first.path("accessToken");
        String r1 = first.path("refreshToken");
        sleepMillis(400);
        String r2 = secondSession(n).path("refreshToken");
        logout(a1, r1).then().statusCode(204);

        logout(a1, r1)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());

        logout(a1, r2).then().statusCode(204); // A1 stays valid until it expires
    }

    // ------------------------------------------------------------------ AC-10

    @Test
    @Tag("AC-10")
    void anotherUsersRefreshTokenIsRefusedAndHisSessionIsUntouched() {
        String u = freshPhone();
        Response user = registerUser("Ravi", "Kumar", u);
        user.then().statusCode(201);
        String r = user.path("refreshToken");
        String v = freshPhone();
        Response visitor = registerUser("Asha", "Rao", v);
        visitor.then().statusCode(201);
        String av = visitor.path("accessToken");

        Response logout = logout(av, r);

        logout.then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
        refresh(r).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-11

    @ParameterizedTest
    @Tag("AC-11")
    @ValueSource(strings = {"", "   "})
    void logoutWithABlankRefreshTokenIsAValidationError(String blank) {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String a = registration.path("accessToken");
        Map<String, Object> body = new HashMap<>();
        body.put("refreshToken", blank);

        given().auth().oauth2(a).contentType(ContentType.JSON).body(body).post(LOGOUT)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("refreshToken"));
    }

    @Test
    @Tag("AC-11")
    void logoutWithAMissingRefreshTokenIsAValidationError() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String a = registration.path("accessToken");

        given().auth().oauth2(a).contentType(ContentType.JSON).body(Map.of()).post(LOGOUT)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"));
    }

    // ------------------------------------------------------------------ AC-20 (within the 60 s grace)

    @Test
    @Tag("AC-20")
    void logoutWithTheReplacedTokenInsideTheGraceIsRefusedAndRevolkesNothing() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String a = registration.path("accessToken");
        String r1 = registration.path("refreshToken");
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");

        logout(a, r1) // inside the 60 s grace: no reuse detection on /logout
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());

        refresh(r2).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-12

    @Test
    @Tag("AC-12")
    void logoutWithoutAUsableBearerTokenIsUnauthenticatedAndTheSessionSurvives() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");
        String body = "{\"refreshToken\":\"" + r1 + "\"}";

        given().contentType(ContentType.JSON).body(body).post(LOGOUT) // no Authorization header
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        given().header("Authorization", "Basic dXNlcjpwYXNz").contentType(ContentType.JSON).body(body).post(LOGOUT)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        given().header("Authorization", "Bearer not-a-jwt").contentType(ContentType.JSON).body(body).post(LOGOUT)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        refresh(r1).then().statusCode(200);
    }
}
