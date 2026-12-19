package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.GuestTestHelper.GUEST;
import static com.cricketauction.functional.GuestTestHelper.ME;
import static com.cricketauction.functional.GuestTestHelper.guestBody;
import static com.cricketauction.functional.GuestTestHelper.me;
import static com.cricketauction.functional.GuestTestHelper.openGuestSession;
import static com.cricketauction.functional.GuestTestHelper.postGuest;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-029 "Guest auctioneer session without registering": the guest session itself (BR-1, AC-1), its validation
 * (400 VALIDATION_FAILED, Q68), refresh and logout (BR-5) and {@code GET /api/v1/me} (AC-7). Auction limits are in
 * FEAT029GuestAuctionLimitFT, lookup limits in FEAT029GuestLookupLimitFT, the per-IP limit in FEAT029GuestRateLimitFT.
 */
@Tag("FEAT-029")
class FEAT029GuestSessionFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1 / BR-1

    @Test
    @Tag("AC-1")
    void guestWithFirstNameGets201WithTokensAndGuestTrue() {
        long outboxBefore = outboxLineCount();

        Response response = given().contentType(ContentType.JSON)
                .body(Map.of("firstName", "Ravi"))
                .post(GUEST);

        response.then()
                .statusCode(201)
                .contentType(ContentType.JSON)
                .body("guest", equalTo(true))
                .body("expiresIn", notNullValue());
        assertThat(response.path("accessToken").toString()).isNotBlank();
        assertThat(response.path("refreshToken").toString()).isNotBlank();
        assertThat(((Number) response.path("expiresIn")).longValue()).isPositive();
        // BR-1: no phone number and no OTP
        assertThat(outboxLineCount()).isEqualTo(outboxBefore);
    }

    @Test
    @Tag("AC-1")
    void contractBodyWithExplicitNullLastNameIsAccepted() {
        postGuest(guestBody("Ravi", null)).then().statusCode(201).body("guest", equalTo(true));
    }

    @Test
    @Tag("AC-1")
    void optionalLastNameIsAccepted() {
        postGuest(guestBody("Ravi", "Kumar")).then().statusCode(201).body("guest", equalTo(true));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void unicodeFirstNameIsAccepted() {
        postGuest(guestBody("रवि", "कुमार")).then().statusCode(201).body("guest", equalTo(true));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void eachGuestRequestReturnsADifferentSession() {
        Response first = openGuestSession("Ravi");
        Response second = openGuestSession("Ravi");

        assertThat(first.path("accessToken").toString()).isNotEqualTo(second.path("accessToken").toString());
        assertThat(first.path("refreshToken").toString()).isNotEqualTo(second.path("refreshToken").toString());
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void requestIdIsEchoedOnSuccessAndOnValidationFailure() {
        given().contentType(ContentType.JSON)
                .header("X-Request-Id", "ft-feat029-201")
                .body(Map.of("firstName", "Ravi"))
                .post(GUEST)
                .then()
                .statusCode(201)
                .header("X-Request-Id", equalTo("ft-feat029-201"));

        given().contentType(ContentType.JSON)
                .header("X-Request-Id", "ft-feat029-400")
                .body(Map.of())
                .post(GUEST)
                .then()
                .statusCode(400)
                .header("X-Request-Id", equalTo("ft-feat029-400"))
                .body("requestId", equalTo("ft-feat029-400"));
    }

    // ------------------------------------------------------------------ BR-1 validation (400 VALIDATION_FAILED, Q68)

    @Test
    @Tag("AC-1")
    void missingFirstNameIsValidationFailed() {
        Response response = postGuest(Map.of("lastName", "Kumar"));

        assertProblem(response, 400, "VALIDATION_FAILED");
        response.then().body("fieldErrors[*].field", hasItem("firstName"));
    }

    @Test
    @Tag("AC-1")
    void emptyBodyObjectIsValidationFailed() {
        Response response = postGuest(Map.of());

        assertProblem(response, 400, "VALIDATION_FAILED");
        response.then().body("fieldErrors[*].field", hasItem("firstName"));
    }

    @Test
    @Tag("AC-1")
    void nullFirstNameIsValidationFailed() {
        Response response = postGuest(guestBody(null, "Kumar"));

        assertProblem(response, 400, "VALIDATION_FAILED");
        response.then().body("fieldErrors[*].field", hasItem("firstName"));
    }

    @ParameterizedTest
    @Tag("AC-1")
    @ValueSource(strings = {"", " ", "   ", "\t"})
    void blankFirstNameIsValidationFailed(String blank) {
        Response response = postGuest(guestBody(blank, null));

        assertProblem(response, 400, "VALIDATION_FAILED");
        response.then().body("fieldErrors[*].field", hasItem("firstName"));
    }

    @Test
    @Tag("EDGE")
    void invalidJsonIsAClientErrorWithProblemDetails() {
        Response response = given().contentType(ContentType.JSON).body("{\"firstName\": ").post(GUEST);

        assertClientProblem(response);
    }

    @Test
    @Tag("EDGE")
    void missingBodyIsAClientErrorWithProblemDetails() {
        Response response = given().contentType(ContentType.JSON).post(GUEST);

        assertClientProblem(response);
    }

    @Test
    @Tag("EDGE")
    void wrongContentTypeIsAClientErrorWithProblemDetails() {
        Response response = given().contentType(ContentType.TEXT).body("firstName=Ravi").post(GUEST);

        assertClientProblem(response);
    }

    // ------------------------------------------------------------------ AC-7 / BR-5 (GET /me)

    @Test
    @Tag("AC-7")
    void guestMeShowsGuestTrueAndNullPhone() {
        String access = openGuestSession("Ravi").path("accessToken");

        Response response = me(access);

        response.then().statusCode(200).contentType(ContentType.JSON).body("guest", equalTo(true));
        Map<String, Object> body = response.path("$");
        assertThat(body).containsKey("phone");
        assertThat(body.get("phone")).isNull();
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void registeredUserMeShowsGuestFalse() {
        String access = registerUser("Asha", "Rao", freshPhone()).then().statusCode(201).extract().path("accessToken");

        me(access).then().statusCode(200).body("guest", equalTo(false));
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void meWithoutTokenIsUnauthenticated() {
        Response response = given().get(ME);

        assertProblem(response, 401, "UNAUTHENTICATED");
    }

    // ------------------------------------------------------------------ BR-5 (refresh and logout)

    @Test
    @Tag("BR-5")
    void guestRefreshGivesANewAccessTokenThatIsStillAGuestAuctioneer() {
        Response session = openGuestSession("Ravi");

        Response refreshed = refresh(session.path("refreshToken"));

        refreshed.then().statusCode(200);
        String newAccess = refreshed.path("accessToken");
        assertThat(newAccess).isNotBlank();
        assertThat(refreshed.path("refreshToken").toString()).isNotBlank();
        me(newAccess).then().statusCode(200).body("guest", equalTo(true));
        postAuction(newAccess, validCreateBody()).then().statusCode(201);
    }

    @Test
    @Tag("BR-5")
    void guestLogoutEndsTheSession() {
        Response session = openGuestSession("Ravi");
        String access = session.path("accessToken");
        String refreshToken = session.path("refreshToken");

        logout(access, refreshToken).then().statusCode(204);

        Response refused = refresh(refreshToken);
        assertProblem(refused, 401, "INVALID_REFRESH_TOKEN");
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void guestLogoutOfTheSameSessionTwiceFails() {
        Response session = openGuestSession("Ravi");
        String access = session.path("accessToken");
        String refreshToken = session.path("refreshToken");
        logout(access, refreshToken).then().statusCode(204);

        Response again = logout(access, refreshToken);

        assertProblem(again, 401, "INVALID_REFRESH_TOKEN");
    }

    // ------------------------------------------------------------------ helpers

    private static void assertClientProblem(Response response) {
        assertThat(response.statusCode()).as("status of %s", response.asString()).isBetween(400, 499);
        assertThat(response.statusCode()).isNotEqualTo(429);
        assertThat(response.contentType()).startsWith("application/problem+json");
        assertThat((Object) response.path("errorCode")).isNotNull();
        assertThat((Object) response.path("requestId")).isNotNull();
    }
}
