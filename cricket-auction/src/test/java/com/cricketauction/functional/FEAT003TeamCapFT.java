package com.cricketauction.functional;

import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static com.cricketauction.functional.TeamTestHelper.teamsPath;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-003 AC-15, AC-16, BR-11 & BR-14: per-auction team cap lowered to 3 via configuration,
 * freeing a slot on delete, editing at cap, and check-order precedence of TEAM_LIMIT_REACHED
 * over owner/name checks (and after auth/content-type/validation/ownership checks).
 */
@Tag("FEAT-003")
class FEAT003TeamCapFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void loweredCapOfThree(DynamicPropertyRegistry registry) {
        registry.add("app.auction.max-teams", () -> "3");
    }

    @Test
    @Tag("AC-15")
    void fourthTeamReturns409TeamLimitReachedAndDeletingOneTeamFreesASlot() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("One", "Owner");
        TestUser o2 = registerUserAccount("Two", "Owner");
        TestUser o3 = registerUserAccount("Three", "Owner");
        TestUser o4 = registerUserAccount("Four", "Owner");

        String auction1 = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auction1, "Team One", o1.phone());
        createTeamId(a.accessToken(), auction1, "Team Two", o2.phone());
        createTeamId(a.accessToken(), auction1, "Team Three", o3.phone());

        // 4th add at cap -> 409 TEAM_LIMIT_REACHED with currentTeams=3, maxTeams=3
        postTeam(a.accessToken(), auction1, teamBody("Team Four", o4.phone()))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_LIMIT_REACHED"))
                .body("currentTeams", equalTo(3))
                .body("maxTeams", equalTo(3))
                .body("requestId", notNullValue());

        listTeams(a.accessToken(), auction1).then().statusCode(200).body("$", hasSize(3));

        // Editing an existing team while at cap is still allowed
        putTeam(a.accessToken(), auction1, t1, editTeamBody("Team One Renamed", o1.phone(), 0))
                .then()
                .statusCode(200)
                .body("name", equalTo("Team One Renamed"))
                .body("version", equalTo(1));

        // Cap is per auction: another auction independently allows 3 teams
        String auction2 = createDraftAuction(a);
        createTeamId(a.accessToken(), auction2, "Other One", o1.phone());
        createTeamId(a.accessToken(), auction2, "Other Two", o2.phone());
        createTeamId(a.accessToken(), auction2, "Other Three", o3.phone());
        postTeam(a.accessToken(), auction2, teamBody("Other Four", o4.phone()))
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("TEAM_LIMIT_REACHED"));

        // Deleting one team frees a slot -> add succeeds with 201
        deleteTeam(a.accessToken(), auction1, t1).then().statusCode(204);
        postTeam(a.accessToken(), auction1, teamBody("Team Four", o4.phone()))
                .then()
                .statusCode(201)
                .body("name", equalTo("Team Four"));
        listTeams(a.accessToken(), auction1).then().statusCode(200).body("$", hasSize(3));
    }

    @Test
    @Tag("AC-16")
    void capCheckRunsBeforeOwnerAndNameChecksAndAfterAuthValidationAndOwnership() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("One", "Owner");
        TestUser o2 = registerUserAccount("Two", "Owner");
        TestUser o3 = registerUserAccount("Three", "Owner");
        String unregistered = freshPhone();

        String auctionId = createDraftAuction(a);
        createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());
        createTeamId(a.accessToken(), auctionId, "Chennai Chargers", o3.phone());

        // At cap: unregistered owner U + taken name -> 409 TEAM_LIMIT_REACHED (cap first!)
        postTeam(a.accessToken(), auctionId, teamBody("Hyderabad Hawks", unregistered))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_LIMIT_REACHED"))
                .body("currentTeams", equalTo(3))
                .body("maxTeams", equalTo(3))
                .body("requestId", notNullValue());

        // At cap: auctioneer A as owner + taken name -> 409 TEAM_LIMIT_REACHED
        postTeam(a.accessToken(), auctionId, teamBody("Hyderabad Hawks", a.phone()))
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("TEAM_LIMIT_REACHED"));

        // At cap: existing owner O1 + taken name -> 409 TEAM_LIMIT_REACHED
        postTeam(a.accessToken(), auctionId, teamBody("Hyderabad Hawks", o1.phone()))
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("TEAM_LIMIT_REACHED"));

        // BR-14: checks before cap still take precedence at cap
        given().contentType(ContentType.JSON).body(teamBody("Fourth", unregistered)).post(teamsPath(auctionId))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        given().auth().oauth2(a.accessToken()).contentType("text/plain").body("{}").post(teamsPath(auctionId))
                .then().statusCode(415).body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));

        postTeam(a.accessToken(), auctionId, teamBody("", "bad"))
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));

        postTeam(b.accessToken(), auctionId, teamBody("Fourth", unregistered))
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));
    }
}
