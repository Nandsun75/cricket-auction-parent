package com.cricketauction.functional;

import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeam;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.extractId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.maskPhone;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.registerUserWithLeadingDigit;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static com.cricketauction.functional.TeamTestHelper.teamsPath;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-003 AC-1..AC-7 & AC-15 (default config): creating teams in a DRAFT auction, name and
 * ownerPhone validation, unregistered owner lookup, auctioneer self-ownership rejection,
 * one-team-per-owner rule, and case-insensitive unique team names.
 */
@Tag("FEAT-003")
class FEAT003TeamCreateFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1 (create happy path)

    @Test
    @Tag("AC-1")
    void auctioneerCreatesTeamWithContractFieldsLocationAndOwnerWithOrWithoutLastName() {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String auctionId = createDraftAuction(auctioneer);

        Response created1 = given().auth().oauth2(auctioneer.accessToken())
                .header("X-Request-Id", "ft-feat003-create-1")
                .contentType(ContentType.JSON)
                .body(teamBody("Hyderabad Hawks", o1.phone()))
                .post(teamsPath(auctionId));

        created1.then()
                .statusCode(201)
                .header("X-Request-Id", equalTo("ft-feat003-create-1"))
                .body("id", greaterThan(0))
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Hyderabad Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(o1.phoneMasked()))
                .body("$", hasKey("logoUrl"))
                .body("logoUrl", nullValue())
                .body("version", equalTo(0))
                .body("createdAt", endsWith("Z"))
                .body("updatedAt", endsWith("Z"));

        long teamId1 = extractId(created1);
        String location = created1.getHeader("Location");
        assertThat(location, matchesPattern("^(https?://[^/]+)?/api/v1/auctions/" + auctionId + "/teams/" + teamId1 + "$"));
        assertThat(Instant.parse(created1.path("createdAt"))).isNotNull();
        assertThat(Instant.parse(created1.path("updatedAt"))).isNotNull();
        assertThat(created1.asString()).doesNotContain(o1.phone());

        // Owner O2 registered with firstName only (no lastName) -> owner.name = "Suresh"
        Response created2 = createTeam(auctioneer.accessToken(), auctionId, "Chennai Chargers", o2.phone());
        created2.then()
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Chennai Chargers"))
                .body("owner.name", equalTo("Suresh"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(o2.phoneMasked()))
                .body("logoUrl", nullValue())
                .body("version", equalTo(0));
        assertThat(created2.asString()).doesNotContain(o2.phone());
    }

    // ------------------------------------------------------------------ AC-2 (name validation & boundaries)

    @Test
    @Tag("AC-2")
    void missingNullOrWrongTypedNameIsRejectedAndCreatesNothing() {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(auctioneer);

        // Missing name
        postTeam(auctioneer.accessToken(), auctionId, Map.of("ownerPhone", o1.phone()))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("name"));

        // Null name
        postTeam(auctioneer.accessToken(), auctionId, teamBody(null, o1.phone()))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        // JSON number 123 for name (no coercion)
        postTeam(auctioneer.accessToken(), auctionId, teamBody(123, o1.phone()))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        // 51 characters
        postTeam(auctioneer.accessToken(), auctionId, teamBody("a".repeat(51), o1.phone()))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        listTeams(auctioneer.accessToken(), auctionId).then().statusCode(200).body("$", empty());
    }

    @ParameterizedTest
    @Tag("AC-2")
    @ValueSource(strings = {"", "   ", "\t\n  "})
    void blankOrWhitespaceOnlyNameIsRejectedAndCreatesNothing(String badName) {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(auctioneer);

        postTeam(auctioneer.accessToken(), auctionId, teamBody(badName, o1.phone()))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("name"));

        listTeams(auctioneer.accessToken(), auctionId).then().statusCode(200).body("$", empty());
    }

    @Test
    @Tag("AC-2")
    void nameLengthBoundariesAndTrimmingAreAcceptedAndStoredTrimmed() {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("One", "Owner");
        TestUser o2 = registerUserAccount("Two", "Owner");
        TestUser o3 = registerUserAccount("Three", "Owner");
        TestUser o4 = registerUserAccount("Four", "Owner");
        String auctionId = createDraftAuction(auctioneer);

        // 1 character (minimum)
        createTeam(auctioneer.accessToken(), auctionId, "X", o1.phone())
                .then()
                .body("name", equalTo("X"));

        // Exactly 50 characters
        String exact50 = "A".repeat(50);
        createTeam(auctioneer.accessToken(), auctionId, exact50, o2.phone())
                .then()
                .body("name", equalTo(exact50));

        // 50 characters with leading and trailing spaces -> trimmed to 50 before length check & storage
        String padded50Core = "B".repeat(50);
        Response padded = createTeam(auctioneer.accessToken(), auctionId, " " + padded50Core + " ", o3.phone());
        padded.then().body("name", equalTo(padded50Core));
        getTeam(auctioneer.accessToken(), auctionId, extractId(padded))
                .then()
                .statusCode(200)
                .body("name", equalTo(padded50Core));

        // Unicode and emoji name trimmed
        createTeam(auctioneer.accessToken(), auctionId, "  🏏 रॉयल चैलेंजर्स  ", o4.phone())
                .then()
                .body("name", equalTo("🏏 रॉयल चैलेंजर्स"));
    }

    // ------------------------------------------------------------------ AC-3 (ownerPhone format)

    @Test
    @Tag("AC-3")
    void missingNullAndNonStringOwnerPhoneAreRejectedAndCreateNothing() {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(auctioneer);

        // Empty object names both required fields
        postTeam(auctioneer.accessToken(), auctionId, Map.of())
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", containsInAnyOrder("name", "ownerPhone"));

        // Missing ownerPhone
        postTeam(auctioneer.accessToken(), auctionId, Map.of("name", "Hyderabad Hawks"))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        // Null ownerPhone
        postTeam(auctioneer.accessToken(), auctionId, teamBody("Hyderabad Hawks", null))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        // JSON number for ownerPhone (no coercion)
        Map<String, Object> numericPhone = new LinkedHashMap<>();
        numericPhone.put("name", "Hyderabad Hawks");
        numericPhone.put("ownerPhone", 9876543210L);
        postTeam(auctioneer.accessToken(), auctionId, numericPhone)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        listTeams(auctioneer.accessToken(), auctionId).then().statusCode(200).body("$", empty());
    }

    @ParameterizedTest
    @Tag("AC-3")
    @ValueSource(strings = {
            "",
            "   ",
            "+919876543210",
            "98765 43210",
            " 9876543210 ",
            "987654321",
            "98765432101",
            "5876543210",
            "0876543210",
            "1876543210",
            "98765abcde"
    })
    void malformedOwnerPhoneStringIsRejectedAndCreatesNothing(String badPhone) {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(auctioneer);

        postTeam(auctioneer.accessToken(), auctionId, teamBody("Hyderabad Hawks", badPhone))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        listTeams(auctioneer.accessToken(), auctionId).then().statusCode(200).body("$", empty());
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void validOwnerPhonesStartingWith6Through9AreAllAccepted() {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(auctioneer);

        char[] digits = {'6', '7', '8', '9'};
        String[] names = {"Sixer", "Sevener", "Eighter", "Niner"};
        for (int i = 0; i < digits.length; i++) {
            char d = digits[i];
            TestUser owner = registerUserWithLeadingDigit(names[i], "Owner", d);
            createTeam(auctioneer.accessToken(), auctionId, "Team " + d, owner.phone())
                    .then()
                    .body("owner.phoneMasked", equalTo(owner.phoneMasked()));
        }
    }

    // ------------------------------------------------------------------ AC-4 (owner not registered)

    @Test
    @Tag("AC-4")
    void unregisteredOwnerPhoneReturns404ThenSucceedsAfterOwnerRegisters() {
        TestUser auctioneer = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(auctioneer);
        String unregisteredPhone = freshPhone();

        postTeam(auctioneer.accessToken(), auctionId, teamBody("Hyderabad Hawks", unregisteredPhone))
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OWNER_NOT_REGISTERED"))
                .body("requestId", notNullValue());

        listTeams(auctioneer.accessToken(), auctionId).then().statusCode(200).body("$", empty());

        // After U registers through FEAT-001, the exact same request succeeds with 201
        registerUser("Uma", "Devi", unregisteredPhone).then().statusCode(201);

        postTeam(auctioneer.accessToken(), auctionId, teamBody("Hyderabad Hawks", unregisteredPhone))
                .then()
                .statusCode(201)
                .body("name", equalTo("Hyderabad Hawks"))
                .body("owner.name", equalTo("Uma Devi"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(maskPhone(unregisteredPhone)));
    }

    // ------------------------------------------------------------------ AC-5 (auctioneer cannot own team)

    @Test
    @Tag("AC-5")
    void auctioneerCannotOwnTeamInOwnAuctionButCanOwnTeamInAnotherUsersAuction() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        String auctionOfA = createDraftAuction(a);
        String auctionOfB = createDraftAuction(b);

        postTeam(a.accessToken(), auctionOfA, teamBody("Self Owned", a.phone()))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTIONEER_CANNOT_OWN_TEAM"))
                .body("requestId", notNullValue());

        listTeams(a.accessToken(), auctionOfA).then().statusCode(200).body("$", empty());

        // In B's auction, A can own a team -> 201
        postTeam(b.accessToken(), auctionOfB, teamBody("Asha Strikers", a.phone()))
                .then()
                .statusCode(201)
                .body("owner.name", equalTo("Asha Rao"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(a.phoneMasked()));
    }

    // ------------------------------------------------------------------ AC-6 (one team per owner per auction)

    @Test
    @Tag("AC-6")
    void ownerCannotOwnTwoTeamsInSameAuctionButCanOwnTeamInAnotherAuction() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auction1 = createDraftAuction(a);
        String auction2 = createDraftAuction(a);

        createTeamId(a.accessToken(), auction1, "Hyderabad Hawks", o1.phone());

        // Second team in same auction with O1 -> 409 OWNER_ALREADY_HAS_TEAM
        postTeam(a.accessToken(), auction1, teamBody("Mumbai Kings", o1.phone()))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OWNER_ALREADY_HAS_TEAM"))
                .body("requestId", notNullValue());

        listTeams(a.accessToken(), auction1).then().statusCode(200).body("$", hasSize(1));

        // Same owner O1 in another of A's auctions -> 201
        postTeam(a.accessToken(), auction2, teamBody("Mumbai Kings", o1.phone()))
                .then()
                .statusCode(201)
                .body("auctionId", equalTo(auction2))
                .body("owner.name", equalTo("Ravi Kumar"));
    }

    // ------------------------------------------------------------------ AC-7 (unique names ignoring case)

    @Test
    @Tag("AC-7")
    void duplicateNameIgnoringCaseOrWhitespaceIsRejectedAndFreedNameOrOtherAuctionIsAllowed() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        TestUser o3 = registerUserAccount("Kiran", "Das");
        String auction1 = createDraftAuction(a);
        String auction2 = createDraftAuction(a);

        long t1 = createTeamId(a.accessToken(), auction1, "Hyderabad Hawks", o1.phone());
        createTeamId(a.accessToken(), auction1, "Mumbai Kings", o2.phone());

        // Lowercase duplicate
        postTeam(a.accessToken(), auction1, teamBody("hyderabad hawks", o3.phone()))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NAME_TAKEN"))
                .body("requestId", notNullValue());

        // Leading/trailing whitespace duplicate
        postTeam(a.accessToken(), auction1, teamBody("  Hyderabad Hawks  ", o3.phone()))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NAME_TAKEN"));

        // Uppercase duplicate
        postTeam(a.accessToken(), auction1, teamBody("HYDERABAD HAWKS", o3.phone()))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NAME_TAKEN"));

        listTeams(a.accessToken(), auction1).then().statusCode(200).body("$", hasSize(2));

        // Same name in another auction -> 201
        postTeam(a.accessToken(), auction2, teamBody("Hyderabad Hawks", o3.phone()))
                .then()
                .statusCode(201)
                .body("name", equalTo("Hyderabad Hawks"));

        // After deleting T1, reusing "Hyderabad Hawks" with O3 succeeds with a new id
        deleteTeam(a.accessToken(), auction1, t1).then().statusCode(204);
        long recreatedId = createTeamId(a.accessToken(), auction1, "Hyderabad Hawks", o3.phone());
        assertThat(recreatedId).isNotEqualTo(t1);
    }

    // ------------------------------------------------------------------ AC-15 (default config below cap)

    @Test
    @Tag("AC-15")
    void addingTeamsBelowDefaultCapReturns201() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(a);

        String[] ownerNames = {"Alpha", "Beta", "Gamma", "Delta"};
        for (int i = 0; i < ownerNames.length; i++) {
            TestUser owner = registerUserAccount(ownerNames[i], "Default");
            postTeam(a.accessToken(), auctionId, teamBody("Default Team " + (i + 1), owner.phone()))
                    .then()
                    .statusCode(201);
        }

        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", hasSize(4));
    }
}
