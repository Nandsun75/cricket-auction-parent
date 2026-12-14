package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.AuctionTestHelper.slab;
import static com.cricketauction.functional.AuctionTestHelper.slabCreateBody;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-002 AC-19, AC-20, AC-22..AC-25 & AC-33: viewing auctions (owner, non-owner, public,
 * bad tokens, not-found ids) and listing auctions (ordering, item shape, status/role filters, paging, auth).
 */
@Tag("FEAT-002")
class FEAT002ViewAndListFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-19 (owner GET)

    @Test
    @Tag("AC-19")
    void ownerViewsDraftAuctionWithAllContractFieldsAndSortedSlabs() {
        String token = registerAuctioneer();
        Map<String, Object> body = slabCreateBody();
        // Send slabs unsorted to confirm GET returns them sorted
        body.put("bidSlabs", List.of(slab(50_000L, 5_000L), slab(10_000L, 1_000L)));
        String id = createAuctionId(token, body);

        given().auth().oauth2(token)
                .header("X-Request-Id", "ft-feat002-get-1")
                .get(AUCTIONS + "/" + id)
                .then()
                .statusCode(200)
                .header("X-Request-Id", equalTo("ft-feat002-get-1"))
                .body("id", equalTo(id))
                .body("name", equalTo("City Premier League 2027"))
                .body("status", equalTo("DRAFT"))
                .body("budgetPerTeam", equalTo(100_000))
                .body("minPlayersPerTeam", equalTo(11))
                .body("maxPlayersPerTeam", equalTo(15))
                .body("minBid", equalTo(1_000))
                .body("bidIncrement", equalTo(500))
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000))
                .body("version", equalTo(0))
                .body("createdAt", endsWith("Z"))
                .body("updatedAt", endsWith("Z"))
                .body("canManage", equalTo(true))
                .body("timing.scheduledStartAt", endsWith("Z"))
                .body("timing.serverTime", endsWith("Z"))
                .body("timing.delayed", equalTo(false))
                .body("timing.delaySeconds", equalTo(0))
                .body("timing", not(hasKey("startedAt")))
                .body("timing", not(hasKey("completedAt")))
                .body("$", not(hasKey("city")));
    }

    // ------------------------------------------------------------------ AC-20 (public, non-owner, bad token, 404)

    @Test
    @Tag("AC-20")
    void publicAndNonOwnerViewsSucceedWithCanManageFalse() {
        String ownerToken = registerAuctioneer("Asha", "Rao");
        String otherToken = registerAuctioneer("Bala", "Nair");
        String id = createAuctionId(ownerToken, slabCreateBody());

        // No Authorization header (public)
        getAuction(id)
                .then()
                .statusCode(200)
                .body("id", equalTo(id))
                .body("name", equalTo("City Premier League 2027"))
                .body("status", equalTo("DRAFT"))
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("canManage", equalTo(false))
                .body("timing.delayed", equalTo(false))
                .body("$", not(hasKey("city")));

        // Another logged-in user B
        getAuction(otherToken, id)
                .then()
                .statusCode(200)
                .body("id", equalTo(id))
                .body("canManage", equalTo(false));
    }

    @Test
    @Tag("AC-20")
    void publicGetRejectsMalformedOrForgedTokensWith401() throws Exception {
        String ownerToken = registerAuctioneer();
        String id = createAuctionId(ownerToken, validCreateBody());

        // Malformed Bearer token
        given().header("Authorization", "Bearer abc.def.ghi")
                .get(AUCTIONS + "/" + id)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        // Empty Bearer token
        given().header("Authorization", "Bearer ")
                .get(AUCTIONS + "/" + id)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Wrong-key JWT
        long now = System.currentTimeMillis() / 1000;
        String iss = jwtPayload(ownerToken).str("iss");
        String wrongKey = signedJwt("some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + randomForgedSub() + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss
                        + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        given().auth().oauth2(wrongKey)
                .get(AUCTIONS + "/" + id)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Altered payload without re-signing
        String[] parts = ownerToken.split("\\.");
        String alteredPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(jwtPayload(ownerToken).raw()
                        .replace(jwtPayload(ownerToken).str("sub"), randomForgedSub())
                        .getBytes(StandardCharsets.UTF_8));
        given().auth().oauth2(parts[0] + "." + alteredPayload + "." + parts[2])
                .get(AUCTIONS + "/" + id)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Wrong issuer, signed with real test key
        String wrongIss = signedJwt(JWT_SECRET,
                "{\"sub\":\"" + jwtPayload(ownerToken).str("sub") + "\",\"roles\":[\"AUCTIONEER\"],"
                        + "\"iss\":\"https://evil.example\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        given().auth().oauth2(wrongIss)
                .get(AUCTIONS + "/" + id)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Invalid token on unknown id still fails at auth (401 before 404)
        given().header("Authorization", "Bearer abc.def.ghi")
                .get(AUCTIONS + "/ZZZZZZZZZZZZ")
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    @ParameterizedTest
    @Tag("AC-20")
    @ValueSource(strings = {"ZZZZZZZZZZZZ", "1", "0", "-1", "short", "aB3dE5fG7hJ9X"})
    void unknownOrNonPublicIdReturns404AuctionNotFound(String badId) {
        getAuction(badId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-22, AC-23 & AC-33 (list, status & role filters)

    @Test
    @Tag("AC-22")
    @Tag("AC-23")
    @Tag("AC-33")
    void listReturnsOwnAuctionsInScheduledOrderWithFiltersAndRev6Fields() {
        String tokenA = registerAuctioneer("Arun", "Das");
        String tokenB = registerAuctioneer("Bina", "Sen");

        Instant in1Day = futureInstant(1, ChronoUnit.DAYS);
        Instant in2Days = futureInstant(2, ChronoUnit.DAYS);
        Instant in3Days = futureInstant(3, ChronoUnit.DAYS);

        String d1 = createAuctionId(tokenA, validCreateBody("D1 Three Days", in3Days));
        String d2 = createAuctionId(tokenA, validCreateBody("D2 One Day", in1Day));
        String d3 = createAuctionId(tokenA, validCreateBody("D3 Two Days First", in2Days));
        String d4 = createAuctionId(tokenA, validCreateBody("D4 Two Days Second", in2Days));
        String b1 = createAuctionId(tokenB, validCreateBody("B1 Other User", in1Day));

        // AC-22: A sees d2, d3, d4, d1 in exact order; never sees b1
        Response listA = listAuctions(tokenA);
        listA.then()
                .statusCode(200)
                .body("page", equalTo(0))
                .body("size", equalTo(20))
                .body("totalElements", equalTo(4))
                .body("items[*].id", contains(d2, d3, d4, d1));

        for (int i = 0; i < 4; i++) {
            String p = "items[" + i + "]";
            listA.then()
                    .body(p + ".status", equalTo("DRAFT"))
                    .body(p + ".scheduledStartAt", endsWith("Z"))
                    .body(p + ".startedAt", nullValue())
                    .body(p + ".completedAt", nullValue())
                    .body(p + ".canManage", equalTo(true))
                    .body(p + ".myRoles", contains("AUCTIONEER"))
                    .body(p + ".myTeam", nullValue())
                    .body(p, not(hasKey("city")))
                    .body(p, not(hasKey("bidSlabs")));
        }

        // AC-22: B sees only b1
        listAuctions(tokenB).then()
                .statusCode(200)
                .body("totalElements", equalTo(1))
                .body("items[*].id", contains(b1));

        // AC-23: status filter & ignored city / unknown params
        given().auth().oauth2(tokenA).queryParam("status", "DRAFT").get(AUCTIONS)
                .then().statusCode(200).body("items[*].id", contains(d2, d3, d4, d1));
        given().auth().oauth2(tokenA).queryParam("status", "LIVE").get(AUCTIONS)
                .then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));
        given().auth().oauth2(tokenA).queryParam("status", "COMPLETED").get(AUCTIONS)
                .then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));
        given().auth().oauth2(tokenA).queryParam("status", "DRAFT", "LIVE").get(AUCTIONS)
                .then().statusCode(200).body("items[*].id", contains(d2, d3, d4, d1));
        given().auth().oauth2(tokenA).queryParam("city", "Hyderabad").queryParam("unused", "1").get(AUCTIONS)
                .then().statusCode(200).body("items[*].id", contains(d2, d3, d4, d1));

        // AC-23: invalid status values
        for (String badStatus : List.of("FOO", "draft", "")) {
            given().auth().oauth2(tokenA).queryParam("status", badStatus).get(AUCTIONS)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("status"));
        }
        given().auth().oauth2(tokenA).queryParam("status", "DRAFT", "FOO").get(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("status"));

        // AC-33: role filter (rev6)
        given().auth().oauth2(tokenA).queryParam("role", "AUCTIONEER").get(AUCTIONS)
                .then().statusCode(200).body("items[*].id", contains(d2, d3, d4, d1)).body("totalElements", equalTo(4));
        given().auth().oauth2(tokenA).queryParam("role", "TEAM_OWNER").get(AUCTIONS)
                .then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));
        given().auth().oauth2(tokenA).queryParam("role", "PLAYER").get(AUCTIONS)
                .then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));
        given().auth().oauth2(tokenA).queryParam("role", "AUCTIONEER", "PLAYER").get(AUCTIONS)
                .then().statusCode(200).body("items[*].id", contains(d2, d3, d4, d1)).body("totalElements", equalTo(4));
        given().auth().oauth2(tokenA).queryParam("role", "TEAM_OWNER", "PLAYER").get(AUCTIONS)
                .then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));

        // AC-33: status AND role combination
        given().auth().oauth2(tokenA)
                .queryParam("status", "LIVE").queryParam("role", "AUCTIONEER").get(AUCTIONS)
                .then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));
        given().auth().oauth2(tokenA)
                .queryParam("status", "DRAFT").queryParam("role", "AUCTIONEER").get(AUCTIONS)
                .then().statusCode(200).body("items[*].id", contains(d2, d3, d4, d1));
        given().auth().oauth2(tokenA)
                .queryParam("status", "DRAFT").queryParam("role", "TEAM_OWNER").get(AUCTIONS)
                .then().statusCode(200).body("items", empty());

        // AC-33: invalid role values
        for (String badRole : List.of("OWNER", "auctioneer", "")) {
            given().auth().oauth2(tokenA).queryParam("role", badRole).get(AUCTIONS)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("role"));
        }
        given().auth().oauth2(tokenA).queryParam("role", "AUCTIONEER", "OWNER").get(AUCTIONS)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("role"));
    }

    @Test
    @Tag("AC-22")
    @Tag("EDGE")
    void newUserWithNoAuctionsReceivesEmptyList() {
        String token = registerAuctioneer();

        listAuctions(token)
                .then()
                .statusCode(200)
                .body("items", empty())
                .body("page", equalTo(0))
                .body("size", equalTo(20))
                .body("totalElements", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-24 (paging)

    @Test
    @Tag("AC-24")
    void pagingWalksAllFiveAuctionsInOrderWithoutGapsOrRepeats() {
        String token = registerAuctioneer();
        // Create in reverse order of scheduledStartAt so BR-17 order is clear
        String a5 = createAuctionId(token, validCreateBody("A5", futureInstant(5, ChronoUnit.DAYS)));
        String a4 = createAuctionId(token, validCreateBody("A4", futureInstant(4, ChronoUnit.DAYS)));
        String a3 = createAuctionId(token, validCreateBody("A3", futureInstant(3, ChronoUnit.DAYS)));
        String a2 = createAuctionId(token, validCreateBody("A2", futureInstant(2, ChronoUnit.DAYS)));
        String a1 = createAuctionId(token, validCreateBody("A1", futureInstant(1, ChronoUnit.DAYS)));

        List<String> collected = new ArrayList<>();

        Response p0 = given().auth().oauth2(token).queryParam("page", 0).queryParam("size", 2).get(AUCTIONS);
        p0.then().statusCode(200)
                .body("page", equalTo(0))
                .body("size", equalTo(2))
                .body("totalElements", equalTo(5))
                .body("items.size()", equalTo(2));
        collected.addAll(p0.path("items[*].id"));

        Response p1 = given().auth().oauth2(token).queryParam("page", 1).queryParam("size", 2).get(AUCTIONS);
        p1.then().statusCode(200)
                .body("page", equalTo(1))
                .body("size", equalTo(2))
                .body("totalElements", equalTo(5))
                .body("items.size()", equalTo(2));
        collected.addAll(p1.path("items[*].id"));

        Response p2 = given().auth().oauth2(token).queryParam("page", 2).queryParam("size", 2).get(AUCTIONS);
        p2.then().statusCode(200)
                .body("page", equalTo(2))
                .body("size", equalTo(2))
                .body("totalElements", equalTo(5))
                .body("items.size()", equalTo(1));
        collected.addAll(p2.path("items[*].id"));

        assertThat(collected).containsExactly(a1, a2, a3, a4, a5);

        // Past the end
        given().auth().oauth2(token).queryParam("page", 3).queryParam("size", 2).get(AUCTIONS)
                .then()
                .statusCode(200)
                .body("page", equalTo(3))
                .body("size", equalTo(2))
                .body("totalElements", equalTo(5))
                .body("items", empty());

        // Valid size boundaries: 1 and 100
        given().auth().oauth2(token).queryParam("size", 1).get(AUCTIONS)
                .then().statusCode(200).body("items.size()", equalTo(1)).body("size", equalTo(1));
        given().auth().oauth2(token).queryParam("size", 100).get(AUCTIONS)
                .then().statusCode(200).body("items.size()", equalTo(5)).body("size", equalTo(100));

        // Defaults when omitted
        listAuctions(token).then().statusCode(200).body("page", equalTo(0)).body("size", equalTo(20));

        // Invalid paging parameters
        for (String badSize : List.of("0", "-1", "101", "abc")) {
            given().auth().oauth2(token).queryParam("size", badSize).get(AUCTIONS)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("size"));
        }
        for (String badPage : List.of("-1", "x")) {
            given().auth().oauth2(token).queryParam("page", badPage).get(AUCTIONS)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("page"));
        }
    }

    // ------------------------------------------------------------------ AC-25 (list auth)

    @Test
    @Tag("AC-25")
    void listWithoutTokenOrWithBadTokenIs401BeforeQueryValidation() {
        given().get(AUCTIONS)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        given().header("Authorization", "Bearer abc.def.ghi")
                .get(AUCTIONS)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // BR-18 check order: 401 runs before 400 query validation
        given().queryParam("status", "FOO").get(AUCTIONS)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }
}
