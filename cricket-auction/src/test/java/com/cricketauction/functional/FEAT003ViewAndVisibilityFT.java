package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamPath;
import static com.cricketauction.functional.TeamTestHelper.teamsPath;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-003 AC-8, AC-9, AC-14 (reads), AC-18 (reads) & BR-1/BR-3/BR-7/BR-12/BR-14:
 * listing and fetching teams publicly and authenticated, creation order, not-found auction/team ids,
 * masked phone visibility rules, and invalid/forged token rejection on public read endpoints.
 */
@Tag("FEAT-003")
class FEAT003ViewAndVisibilityFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-8 (list & get)

    @Test
    @Tag("AC-8")
    void emptyAuctionReturnsEmptyListAndAddedTeamsAppearInCreationOrder() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        TestUser o3 = registerUserAccount("Kiran", "Das");
        String auctionId = createDraftAuction(a);

        // Empty auction -> []
        given().header("X-Request-Id", "ft-feat003-empty-1")
                .get(teamsPath(auctionId))
                .then()
                .statusCode(200)
                .header("X-Request-Id", equalTo("ft-feat003-empty-1"))
                .body("$", empty());

        // Add T1, T2, T3 in non-alphabetical order to confirm creation order
        long t1 = createTeamId(a.accessToken(), auctionId, "Zulu Strikers", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Alpha Lions", o2.phone());
        long t3 = createTeamId(a.accessToken(), auctionId, "Middle Hawks", o3.phone());

        // Public list returns exact creation order [T1, T2, T3]
        Response listed = listTeams(auctionId);
        listed.then()
                .statusCode(200)
                .body("$", hasSize(3))
                .body("$[*].name", contains("Zulu Strikers", "Alpha Lions", "Middle Hawks"))
                .body("$[*].owner.name", contains("Ravi Kumar", "Suresh", "Kiran Das"))
                .body("$[*].owner.status", contains("PENDING", "PENDING", "PENDING"))
                .body("$[*].auctionId", contains(auctionId, auctionId, auctionId));

        List<Number> listedIds = listed.path("$[*].id");
        assertThat(listedIds.stream().map(Number::longValue).toList()).containsExactly(t1, t2, t3);

        // GET single team returns full contract fields
        Response fetched = given().auth().oauth2(a.accessToken())
                .header("X-Request-Id", "ft-feat003-get-1")
                .get(teamPath(auctionId, t1));
        fetched.then()
                .statusCode(200)
                .header("X-Request-Id", equalTo("ft-feat003-get-1"))
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Zulu Strikers"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(o1.phoneMasked()))
                .body("$", hasKey("logoUrl"))
                .body("logoUrl", nullValue())
                .body("version", equalTo(0))
                .body("createdAt", endsWith("Z"))
                .body("updatedAt", endsWith("Z"));
        assertThat(((Number) fetched.path("id")).longValue()).isEqualTo(t1);
    }

    @Test
    @Tag("AC-8")
    void teamIdOfAnotherAuctionReturns404TeamNotFound() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auction1 = createDraftAuction(a);
        String auction2 = createDraftAuction(a);
        long teamInAuction1 = createTeamId(a.accessToken(), auction1, "Hyderabad Hawks", o1.phone());

        getTeam(auction2, teamInAuction1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NOT_FOUND"))
                .body("requestId", notNullValue());

        getTeam(a.accessToken(), auction2, teamInAuction1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NOT_FOUND"));
    }

    @ParameterizedTest
    @Tag("AC-8")
    @ValueSource(strings = {"999999999", "0", "-1", "abc", "1.5", "99999999999999999999"})
    void unknownOrInvalidTeamIdReturns404TeamNotFound(String badTeamId) {
        TestUser a = registerUserAccount("Asha", "Rao");
        String auctionId = createDraftAuction(a);

        getTeam(auctionId, badTeamId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NOT_FOUND"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-9 (masked phone visibility)

    @Test
    @Tag("AC-9")
    void phoneMaskedIsVisibleOnlyToAuctioneerAndThatTeamsOwnerAndFullPhoneNeverAppears() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String auctionId = createDraftAuction(a);

        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());

        // 1. Auctioneer A sees phoneMasked on BOTH teams (list + single)
        Response listAsA = listTeams(a.accessToken(), auctionId);
        listAsA.then()
                .statusCode(200)
                .body("$[0].owner.phoneMasked", equalTo(o1.phoneMasked()))
                .body("$[1].owner.phoneMasked", equalTo(o2.phoneMasked()));
        assertNoFullPhone(listAsA, o1, o2);

        Response getT1AsA = getTeam(a.accessToken(), auctionId, t1);
        getT1AsA.then().statusCode(200).body("owner.phoneMasked", equalTo(o1.phoneMasked()));
        assertNoFullPhone(getT1AsA, o1, o2);

        Response getT2AsA = getTeam(a.accessToken(), auctionId, t2);
        getT2AsA.then().statusCode(200).body("owner.phoneMasked", equalTo(o2.phoneMasked()));
        assertNoFullPhone(getT2AsA, o1, o2);

        // 2. Owner O1 sees phoneMasked on T1 ONLY; T2's owner has NO phoneMasked key
        Response listAsO1 = listTeams(o1.accessToken(), auctionId);
        listAsO1.then()
                .statusCode(200)
                .body("$[0].owner.phoneMasked", equalTo(o1.phoneMasked()))
                .body("$[1].owner.name", equalTo("Suresh"))
                .body("$[1].owner.status", equalTo("PENDING"))
                .body("$[1].owner", not(hasKey("phoneMasked")));
        assertNoFullPhone(listAsO1, o1, o2);

        Response getT1AsO1 = getTeam(o1.accessToken(), auctionId, t1);
        getT1AsO1.then().statusCode(200).body("owner.phoneMasked", equalTo(o1.phoneMasked()));
        assertNoFullPhone(getT1AsO1, o1, o2);

        Response getT2AsO1 = getTeam(o1.accessToken(), auctionId, t2);
        getT2AsO1.then()
                .statusCode(200)
                .body("owner.name", equalTo("Suresh"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner", not(hasKey("phoneMasked")));
        assertNoFullPhone(getT2AsO1, o1, o2);

        // 3. Owner O2 sees phoneMasked on T2 ONLY; T1's owner has NO phoneMasked key
        Response listAsO2 = listTeams(o2.accessToken(), auctionId);
        listAsO2.then()
                .statusCode(200)
                .body("$[0].owner", not(hasKey("phoneMasked")))
                .body("$[1].owner.phoneMasked", equalTo(o2.phoneMasked()));
        assertNoFullPhone(listAsO2, o1, o2);

        // 4. Another logged-in user B sees NO phoneMasked on either team (list + single)
        Response listAsB = listTeams(b.accessToken(), auctionId);
        listAsB.then()
                .statusCode(200)
                .body("$[0].owner.name", equalTo("Ravi Kumar"))
                .body("$[0].owner.status", equalTo("PENDING"))
                .body("$[0].owner", not(hasKey("phoneMasked")))
                .body("$[1].owner.name", equalTo("Suresh"))
                .body("$[1].owner.status", equalTo("PENDING"))
                .body("$[1].owner", not(hasKey("phoneMasked")));
        assertNoFullPhone(listAsB, o1, o2);

        Response getT1AsB = getTeam(b.accessToken(), auctionId, t1);
        getT1AsB.then().statusCode(200).body("owner", not(hasKey("phoneMasked")));
        assertNoFullPhone(getT1AsB, o1, o2);

        // 5. Caller without a token sees NO phoneMasked on either team (list + single)
        Response listAnon = listTeams(auctionId);
        listAnon.then()
                .statusCode(200)
                .body("$[0].owner.name", equalTo("Ravi Kumar"))
                .body("$[0].owner.status", equalTo("PENDING"))
                .body("$[0].owner", not(hasKey("phoneMasked")))
                .body("$[1].owner.name", equalTo("Suresh"))
                .body("$[1].owner.status", equalTo("PENDING"))
                .body("$[1].owner", not(hasKey("phoneMasked")));
        assertNoFullPhone(listAnon, o1, o2);

        Response getT1Anon = getTeam(auctionId, t1);
        getT1Anon.then().statusCode(200).body("owner", not(hasKey("phoneMasked")));
        assertNoFullPhone(getT1Anon, o1, o2);
    }

    // ------------------------------------------------------------------ AC-14 (unknown auction on reads)

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"ZZZZZZZZZZZZ", "1", "0", "-1", "short"})
    void unknownAuctionIdReturns404AuctionNotFoundOnListAndGetForEveryCaller(String badAuctionId) {
        TestUser a = registerUserAccount("Asha", "Rao");

        // Unauthenticated list & get (even with non-numeric teamId -> 404 AUCTION_NOT_FOUND first, BR-14)
        listTeams(badAuctionId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"))
                .body("requestId", notNullValue());

        getTeam(badAuctionId, 1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        getTeam(badAuctionId, "abc")
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // Authenticated list & get
        listTeams(a.accessToken(), badAuctionId)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        getTeam(a.accessToken(), badAuctionId, 1)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ AC-18 (tokens on public reads)

    @Test
    @Tag("AC-18")
    void publicListAndGetRejectMalformedAndForgedTokensWith401BeforeNotFound() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // No token -> 200 on both list & get
        listTeams(auctionId).then().statusCode(200).body("$", hasSize(1));
        getTeam(auctionId, t1).then().statusCode(200).body("name", equalTo("Hyderabad Hawks"));

        // Malformed Bearer token -> 401 on list, get, and unknown auction (BR-14: 401 before 404)
        for (String path : List.of(teamsPath(auctionId), teamPath(auctionId, t1), teamsPath("ZZZZZZZZZZZZ"), teamPath("ZZZZZZZZZZZZ", 1))) {
            given().header("Authorization", "Bearer abc.def.ghi")
                    .get(path)
                    .then()
                    .statusCode(401)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("UNAUTHENTICATED"))
                    .body("requestId", notNullValue());
        }

        // Empty Bearer header
        given().header("Authorization", "Bearer ")
                .get(teamsPath(auctionId))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Wrong-key JWT
        long now = System.currentTimeMillis() / 1000;
        String iss = jwtPayload(a.accessToken()).str("iss");
        String wrongKey = signedJwt("some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + randomForgedSub() + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss
                        + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        given().auth().oauth2(wrongKey).get(teamsPath(auctionId))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));
        given().auth().oauth2(wrongKey).get(teamPath(auctionId, t1))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        // Altered payload without re-signing
        String[] parts = a.accessToken().split("\\.");
        String alteredPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(jwtPayload(a.accessToken()).raw()
                        .replace(jwtPayload(a.accessToken()).str("sub"), randomForgedSub())
                        .getBytes(StandardCharsets.UTF_8));
        given().auth().oauth2(parts[0] + "." + alteredPayload + "." + parts[2])
                .get(teamPath(auctionId, t1))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Wrong issuer, signed with real test key
        String wrongIss = signedJwt(JWT_SECRET,
                "{\"sub\":\"" + jwtPayload(a.accessToken()).str("sub") + "\",\"roles\":[\"AUCTIONEER\"],"
                        + "\"iss\":\"https://evil.example\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        given().auth().oauth2(wrongIss)
                .get(teamsPath(auctionId))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    private static void assertNoFullPhone(Response response, TestUser... users) {
        String raw = response.asString();
        for (TestUser u : users) {
            assertThat(raw).doesNotContain(u.phone());
        }
    }
}
