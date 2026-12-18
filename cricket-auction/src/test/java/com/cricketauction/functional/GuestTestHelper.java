package com.cricketauction.functional;

import static io.restassured.RestAssured.given;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP-only helpers for FEAT-029 (guest auctioneer sessions): {@code POST /api/v1/auth/guest} and
 * {@code GET /api/v1/me}. Owned by the functional-tester agent; never imports application classes.
 */
final class GuestTestHelper {

    static final String GUEST = "/api/v1/auth/guest";
    static final String ME = "/api/v1/me";

    private GuestTestHelper() {}

    /** A guest body; {@code lastName} is sent as an explicit JSON null when {@code null}. */
    static Map<String, Object> guestBody(Object firstName, Object lastName) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", firstName);
        body.put("lastName", lastName);
        return body;
    }

    static Response postGuest(Object body) {
        return given().contentType(ContentType.JSON).body(body).post(GUEST);
    }

    /** Opens a guest session (expects 201) and returns the response. */
    static Response openGuestSession(String firstName) {
        Response response = postGuest(Map.of("firstName", firstName));
        response.then().statusCode(201);
        return response;
    }

    /** A fresh guest as a TestUser: no phone, one access token. */
    static TestUser freshGuest() {
        return new TestUser(null, openGuestSession("Ravi").path("accessToken"), "Ravi", null);
    }

    static Response me(String accessToken) {
        return given().auth().oauth2(accessToken).get(ME);
    }
}
