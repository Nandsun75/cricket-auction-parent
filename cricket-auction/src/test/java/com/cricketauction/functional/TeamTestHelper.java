package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared HTTP-only helpers and fixtures for FEAT-003 (and later EPIC-001 team) functional tests.
 * Owned by the functional-tester agent; never imports application classes.
 */
final class TeamTestHelper {

    private static final SecureRandom RANDOM = new SecureRandom();

    private TeamTestHelper() {}

    /** A user registered once via FEAT-001, carrying their single access token and expected display fields. */
    record TestUser(String phone, String accessToken, String fullName, String phoneMasked) {}

    /** Registers a fresh user once (FEAT-001) and returns their single access token and phone details. */
    static TestUser registerUserAccount(String firstName, String lastName) {
        String phone = FunctionalTestSupport.freshPhone();
        return registerUserAccountWithPhone(firstName, lastName, phone);
    }

    /** Registers a fresh user with a specific leading digit (6-9) once (FEAT-001). */
    static TestUser registerUserWithLeadingDigit(String firstName, String lastName, char firstDigit) {
        String phone = freshPhoneWithLeadingDigit(firstDigit);
        return registerUserAccountWithPhone(firstName, lastName, phone);
    }

    static TestUser registerUserAccountWithPhone(String firstName, String lastName, String phone) {
        Response response = FunctionalTestSupport.registerUser(firstName, lastName, phone);
        response.then().statusCode(201);
        String token = response.path("accessToken");
        String fullName = (lastName == null || lastName.isBlank()) ? firstName : firstName + " " + lastName;
        return new TestUser(phone, token, fullName, maskPhone(phone));
    }

    /** Generates a fresh 10-digit mobile number starting with the given digit ('6'-'9'). */
    static String freshPhoneWithLeadingDigit(char firstDigit) {
        StringBuilder sb = new StringBuilder(10);
        sb.append(firstDigit);
        for (int i = 0; i < 9; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    /** Replaces digits 3..8 of a 10-digit Indian mobile number with '*', matching BR-7 / FEAT-022. */
    static String maskPhone(String phone) {
        return phone.substring(0, 2) + "******" + phone.substring(8, 10);
    }

    static String createDraftAuction(TestUser auctioneer) {
        return createAuctionId(auctioneer.accessToken(), validCreateBody());
    }

    // ---------------------------------------------------------------- paths & request bodies

    static String teamsPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/teams";
    }

    static String teamPath(String auctionId, Object teamId) {
        return teamsPath(auctionId) + "/" + teamId;
    }

    static Map<String, Object> teamBody(Object name, Object ownerPhone) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("ownerPhone", ownerPhone);
        return body;
    }

    static Map<String, Object> editTeamBody(Object name, Object ownerPhone, Object version) {
        Map<String, Object> body = teamBody(name, ownerPhone);
        body.put("version", version);
        return body;
    }

    // ---------------------------------------------------------------- HTTP wrappers

    static Response postTeam(String token, String auctionId, Object body) {
        return given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(body)
                .post(teamsPath(auctionId));
    }

    static Response createTeam(String token, String auctionId, String name, String ownerPhone) {
        Response response = postTeam(token, auctionId, teamBody(name, ownerPhone));
        response.then().statusCode(201);
        return response;
    }

    static long createTeamId(String token, String auctionId, String name, String ownerPhone) {
        return extractId(createTeam(token, auctionId, name, ownerPhone));
    }

    static Response listTeams(String auctionId) {
        return given().get(teamsPath(auctionId));
    }

    static Response listTeams(String token, String auctionId) {
        return given().auth().oauth2(token).get(teamsPath(auctionId));
    }

    static Response getTeam(String auctionId, Object teamId) {
        return given().get(teamPath(auctionId, teamId));
    }

    static Response getTeam(String token, String auctionId, Object teamId) {
        return given().auth().oauth2(token).get(teamPath(auctionId, teamId));
    }

    static Response putTeam(String token, String auctionId, Object teamId, Object body) {
        return given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(body)
                .put(teamPath(auctionId, teamId));
    }

    static Response deleteTeam(String token, String auctionId, Object teamId) {
        return given().auth().oauth2(token).delete(teamPath(auctionId, teamId));
    }

    static long extractId(Response response) {
        return ((Number) response.path("id")).longValue();
    }
}
