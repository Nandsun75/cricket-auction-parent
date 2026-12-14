package com.cricketauction.functional;

import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-003 AC-18 & BR-1: an expired access token returns 401 UNAUTHENTICATED on every team
 * endpoint, including the public GET list and GET single endpoints.
 */
@Tag("FEAT-003")
class FEAT003ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-18")
    void expiredAccessTokenReturns401OnPublicReadsAndProtectedWritesWhileUnauthenticatedReadsWork() {
        String phoneA = freshPhone();
        Response regA = registerUser("Asha", "Rao", phoneA);
        regA.then().statusCode(201).body("expiresIn", equalTo(2));
        String tokenA = regA.path("accessToken");
        TestUser a = new TestUser(phoneA, tokenA, "Asha Rao", TeamTestHelper.maskPhone(phoneA));

        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);

        String auctionId = createDraftAuction(a);
        long teamId = createTeamId(tokenA, auctionId, "Hyderabad Hawks", o1.phone());

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3000);

        // Public reads with expired token -> 401 UNAUTHENTICATED
        listTeams(tokenA, auctionId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        getTeam(tokenA, auctionId, teamId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        // Public reads without token still return 200
        listTeams(auctionId).then().statusCode(200).body("$", hasSize(1));
        getTeam(auctionId, teamId).then().statusCode(200).body("name", equalTo("Hyderabad Hawks"));

        // Protected writes with expired token -> 401 UNAUTHENTICATED
        postTeam(tokenA, auctionId, teamBody("Mumbai Kings", o2.phone()))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        putTeam(tokenA, auctionId, teamId, editTeamBody("Renamed", o1.phone(), 0))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        deleteTeam(tokenA, auctionId, teamId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }
}
