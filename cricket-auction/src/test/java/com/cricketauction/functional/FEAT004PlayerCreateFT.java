package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.ROUND_AMOUNT_MESSAGE;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.BUDGET_MESSAGE_100000;
import static com.cricketauction.functional.PlayerTestHelper.MIN_BID_MESSAGE_1000;
import static com.cricketauction.functional.PlayerTestHelper.createPlayer;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.playersPath;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-004 AC-1..AC-5 & AC-21: creating players, validating firstName/lastName/role/phone/basePrice,
 * boundaries, duplicate names, and one-phone-per-auction uniqueness including under concurrency.
 */
@Tag("FEAT-004")
class FEAT004PlayerCreateFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1 (happy path)

    @Test
    @Tag("AC-1")
    void ownerAddsValidPlayerWithContractFieldsLocationHeaderAndRequestIdEcho() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        Response response = given().auth().oauth2(token)
                .header("X-Request-Id", "ft-feat004-create-1")
                .contentType(ContentType.JSON)
                .body(validPlayerBody())
                .post(playersPath(auctionId));

        response.then()
                .statusCode(201)
                .header("X-Request-Id", equalTo("ft-feat004-create-1"))
                .body("id", greaterThan(0))
                .body("auctionId", equalTo(auctionId))
                .body("firstName", equalTo("Rohit"))
                .body("lastName", equalTo("Sharma"))
                .body("role", equalTo("BATSMAN"))
                .body("phone", equalTo("9876543210"))
                .body("basePrice", equalTo(2_000))
                .body("status", equalTo("AVAILABLE"))
                .body("photoUrl", nullValue())
                .body("version", equalTo(0))
                .body("createdAt", endsWith("Z"))
                .body("updatedAt", endsWith("Z"))
                .body("$", not(hasKey("soldPrice")))
                .body("$", not(hasKey("soldTeamId")))
                .body("$", not(hasKey("soldAt")));

        long playerId = ((Number) response.path("id")).longValue();
        String location = response.getHeader("Location");
        assertThat(
                location,
                matchesPattern("^(https?://[^/]+)?/api/v1/auctions/" + auctionId + "/players/" + playerId + "$"));
        assertThat(Instant.parse(response.path("createdAt"))).isEqualTo(Instant.parse(response.path("updatedAt")));
    }

    // ------------------------------------------------------------------ AC-2 (phone)

    @Test
    @Tag("AC-2")
    void phoneMissingNullOrEmptyIsStoredAsNullAndSingleDigitAndTenDigitPhonesAreAccepted() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        // Missing phone
        Map<String, Object> missing = validPlayerBody();
        missing.remove("phone");
        postPlayer(token, auctionId, missing)
                .then()
                .statusCode(201)
                .body("$", hasKey("phone"))
                .body("phone", nullValue());

        // Explicit null phone
        Map<String, Object> explicitNull = validPlayerBody();
        explicitNull.put("phone", null);
        postPlayer(token, auctionId, explicitNull)
                .then()
                .statusCode(201)
                .body("$", hasKey("phone"))
                .body("phone", nullValue());

        // Empty string phone
        Map<String, Object> empty = validPlayerBody();
        empty.put("phone", "");
        postPlayer(token, auctionId, empty)
                .then()
                .statusCode(201)
                .body("$", hasKey("phone"))
                .body("phone", nullValue());

        // 1-digit boundary "1" (AC-2) and "0" (EDGE: matches ^[0-9]{1,10}$)
        Map<String, Object> oneDigit = validPlayerBody();
        oneDigit.put("phone", "1");
        postPlayer(token, auctionId, oneDigit).then().statusCode(201).body("phone", equalTo("1"));

        Map<String, Object> zeroDigit = validPlayerBody();
        zeroDigit.put("phone", "0");
        postPlayer(token, auctionId, zeroDigit).then().statusCode(201).body("phone", equalTo("0"));

        // 10-digit boundary
        Map<String, Object> tenDigits = validPlayerBody();
        tenDigits.put("phone", "9876543210");
        postPlayer(token, auctionId, tenDigits).then().statusCode(201).body("phone", equalTo("9876543210"));
    }

    @ParameterizedTest
    @Tag("AC-2")
    @ValueSource(
            strings = {
                "+919876543210",
                "98765 43210",
                "98765-43210",
                "98765432101",
                "   ",
                " 9876543210 ",
                "98765abcde"
            })
    void invalidPhoneStringsAreRejectedWith400NamingPhone(String badPhone) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        Map<String, Object> body = validPlayerBody();
        body.put("phone", badPhone);

        postPlayer(token, auctionId, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("phone"));

        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(0));
    }

    @Test
    @Tag("AC-2")
    void numericPhoneIsRejectedWithoutCoercion() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body("{\"firstName\":\"Rohit\",\"lastName\":\"Sharma\",\"role\":\"BATSMAN\","
                        + "\"phone\":9876543210,\"basePrice\":2000}")
                .post(playersPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("phone"));
    }

    // ------------------------------------------------------------------ AC-3 (names)

    @Test
    @Tag("AC-3")
    void firstNameIsTrimmedAndEnforces1To30CharacterBounds() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        // Leading & trailing spaces trimmed
        Map<String, Object> trimmed = validPlayerWithoutPhone("  Rohit  ", "Sharma", "BATSMAN", 2_000L);
        postPlayer(token, auctionId, trimmed).then().statusCode(201).body("firstName", equalTo("Rohit"));

        // 1 character boundary
        Map<String, Object> oneChar = validPlayerWithoutPhone("R", null, "BATSMAN", null);
        postPlayer(token, auctionId, oneChar).then().statusCode(201).body("firstName", equalTo("R"));

        // Exact 30 characters
        String exact30 = "A".repeat(30);
        Map<String, Object> maxLen = validPlayerWithoutPhone(exact30, null, "BATSMAN", null);
        postPlayer(token, auctionId, maxLen).then().statusCode(201).body("firstName", equalTo(exact30));

        // 30 characters padded with spaces before and after -> trimmed to 30 and accepted
        Map<String, Object> padded30 = validPlayerWithoutPhone(" " + exact30 + " ", null, "BATSMAN", null);
        Response paddedResp = postPlayer(token, auctionId, padded30);
        paddedResp.then().statusCode(201).body("firstName", equalTo(exact30));
        long paddedId = ((Number) paddedResp.path("id")).longValue();
        getPlayer(token, auctionId, paddedId).then().statusCode(200).body("firstName", equalTo(exact30));

        // 31 characters -> 400
        Map<String, Object> over30 = validPlayerWithoutPhone("A".repeat(31), null, "BATSMAN", null);
        postPlayer(token, auctionId, over30)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        // Missing, null, empty, whitespace-only -> 400
        Map<String, Object> missing = validPlayerWithoutPhone("Rohit", null, "BATSMAN", null);
        missing.remove("firstName");
        postPlayer(token, auctionId, missing)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        for (Object bad : new Object[] {null, "", "   "}) {
            Map<String, Object> body = validPlayerWithoutPhone("Rohit", null, "BATSMAN", null);
            body.put("firstName", bad);
            postPlayer(token, auctionId, body)
                    .then()
                    .statusCode(400)
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("firstName"));
        }
    }

    @Test
    @Tag("AC-3")
    void lastNameIsOptionalTrimmedAndEnforcesMax30CharactersAndDuplicateNamesAreAllowed() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        // Missing lastName -> null
        Map<String, Object> missing = minimalPlayerBody("Rohit", "BATSMAN");
        postPlayer(token, auctionId, missing)
                .then()
                .statusCode(201)
                .body("$", hasKey("lastName"))
                .body("lastName", nullValue());

        // null, "", "   " -> null
        for (Object blank : new Object[] {null, "", "   "}) {
            Map<String, Object> body = minimalPlayerBody("Rohit", "BATSMAN");
            body.put("lastName", blank);
            postPlayer(token, auctionId, body).then().statusCode(201).body("lastName", nullValue());
        }

        // Trimmed lastName, exact 30 chars, padded 30 chars
        String exact30 = "B".repeat(30);
        postPlayer(token, auctionId, validPlayerWithoutPhone("Rohit", "  Sharma  ", "BATSMAN", null))
                .then()
                .statusCode(201)
                .body("lastName", equalTo("Sharma"));
        postPlayer(token, auctionId, validPlayerWithoutPhone("Rohit", exact30, "BATSMAN", null))
                .then()
                .statusCode(201)
                .body("lastName", equalTo(exact30));
        postPlayer(token, auctionId, validPlayerWithoutPhone("Rohit", " " + exact30 + " ", "BATSMAN", null))
                .then()
                .statusCode(201)
                .body("lastName", equalTo(exact30));

        // 31 chars -> 400
        postPlayer(token, auctionId, validPlayerWithoutPhone("Rohit", "B".repeat(31), "BATSMAN", null))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("lastName"));

        // Duplicate names "Rohit Sharma" both succeed (without phone and with distinct phones)
        Map<String, Object> dup1 = validPlayerWithoutPhone("Rohit", "Sharma", "BATSMAN", 2_000L);
        Map<String, Object> dup2 = validPlayerWithoutPhone("Rohit", "Sharma", "BATSMAN", 2_000L);
        long id1 = createPlayerId(token, auctionId, dup1);
        long id2 = createPlayerId(token, auctionId, dup2);
        assertThat(id1).isNotEqualTo(id2);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void unicodeAndEmojiPlayerNamesAreAcceptedAndTrimmed() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        Map<String, Object> body = validPlayerWithoutPhone("  रोहित 🏏  ", "  शर्मा  ", "BATSMAN", null);
        postPlayer(token, auctionId, body)
                .then()
                .statusCode(201)
                .body("firstName", equalTo("रोहित 🏏"))
                .body("lastName", equalTo("शर्मा"));
    }

    // ------------------------------------------------------------------ AC-4 (role)

    @ParameterizedTest
    @Tag("AC-4")
    @ValueSource(strings = {"BATSMAN", "BOWLER", "ALL_ROUNDER", "WICKET_KEEPER"})
    void allFourValidPlayerRolesAreAccepted(String role) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        postPlayer(token, auctionId, minimalPlayerBody("Virat", role))
                .then()
                .statusCode(201)
                .body("role", equalTo(role));
    }

    @ParameterizedTest
    @Tag("AC-4")
    @ValueSource(strings = {"", "   ", "batsman", "All-rounder", "KEEPER", " BATSMAN "})
    void invalidPlayerRolesAreRejectedNamingRole(String badRole) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        Map<String, Object> body = minimalPlayerBody("Virat", badRole);
        postPlayer(token, auctionId, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("role"));
    }

    @Test
    @Tag("AC-4")
    void missingOrNullRoleIsRejectedNamingRole() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        Map<String, Object> missing = minimalPlayerBody("Virat", "BATSMAN");
        missing.remove("role");
        postPlayer(token, auctionId, missing)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("role"));

        Map<String, Object> explicitNull = minimalPlayerBody("Virat", "BATSMAN");
        explicitNull.put("role", null);
        postPlayer(token, auctionId, explicitNull)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("role"));
    }

    // ------------------------------------------------------------------ AC-5 (basePrice)

    @Test
    @Tag("AC-5")
    void basePriceOptionalAndAcceptsRoundValuesBetweenMinBidAndBudgetInclusive() {
        String token = registerAuctioneer();
        // Default auction: minBid = 1,000, budgetPerTeam = 100,000
        String auctionId = createAuctionId(token, validCreateBody());

        // Missing basePrice -> null
        postPlayer(token, auctionId, minimalPlayerBody("NoBase1", "BATSMAN"))
                .then()
                .statusCode(201)
                .body("$", hasKey("basePrice"))
                .body("basePrice", nullValue());

        // Explicit null basePrice -> null
        Map<String, Object> explicitNull = minimalPlayerBody("NoBase2", "BATSMAN");
        explicitNull.put("basePrice", null);
        postPlayer(token, auctionId, explicitNull)
                .then()
                .statusCode(201)
                .body("basePrice", nullValue());

        // Equal to minBid, middle round values, equal to budgetPerTeam
        for (long valid : new long[] {1_000L, 2_000L, 50_000L, 100_000L}) {
            postPlayer(token, auctionId, validPlayerWithoutPhone("P" + valid, null, "BATSMAN", valid))
                    .then()
                    .statusCode(201)
                    .body("basePrice", equalTo((int) valid));
        }
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void basePriceAcceptsGlobalMin1AndMaxOneBillionWhenAuctionAllowsThem() {
        String token = registerAuctioneer();
        Map<String, Object> wideAuction = validCreateBody();
        wideAuction.put("budgetPerTeam", 1_000_000_000L);
        wideAuction.put("minPlayersPerTeam", 1);
        wideAuction.put("maxPlayersPerTeam", 1);
        wideAuction.put("minBid", 1L);
        wideAuction.put("bidIncrement", 1L);
        String auctionId = createAuctionId(token, wideAuction);

        postPlayer(token, auctionId, validPlayerWithoutPhone("MinOne", null, "BATSMAN", 1L))
                .then()
                .statusCode(201)
                .body("basePrice", equalTo(1));

        postPlayer(token, auctionId, validPlayerWithoutPhone("MaxBillion", null, "BATSMAN", 1_000_000_000L))
                .then()
                .statusCode(201)
                .body("basePrice", equalTo(1_000_000_000));

        // 1,000,000,001 exceeds budget & is non-round -> 400
        postPlayer(token, auctionId, validPlayerWithoutPhone("OverBillion", null, "BATSMAN", 1_000_000_001L))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"));
    }

    @ParameterizedTest
    @Tag("AC-5")
    @ValueSource(longs = {900L, 100L})
    void basePriceBelowAuctionMinBidIsRejectedWithMinBidMessage(long tooLow) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        postPlayer(token, auctionId, validPlayerWithoutPhone("Low", null, "BATSMAN", tooLow))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"))
                .body("fieldErrors[?(@.field == 'basePrice')].message", hasItem(containsString(MIN_BID_MESSAGE_1000)));
    }

    @ParameterizedTest
    @Tag("AC-5")
    @ValueSource(longs = {200_000L, 1_000_000_000L})
    void basePriceAboveAuctionBudgetIsRejectedWithBudgetMessage(long tooHigh) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        postPlayer(token, auctionId, validPlayerWithoutPhone("High", null, "BATSMAN", tooHigh))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"))
                .body("fieldErrors[?(@.field == 'basePrice')].message", hasItem(containsString(BUDGET_MESSAGE_100000)));
    }

    @ParameterizedTest
    @Tag("AC-5")
    @ValueSource(longs = {1_500L, 2_500L})
    void nonRoundBasePriceIsRejectedWithRoundNumberMessage(long nonRound) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        postPlayer(token, auctionId, validPlayerWithoutPhone("NonRound", null, "BATSMAN", nonRound))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"))
                .body("fieldErrors[?(@.field == 'basePrice')].message", hasItem(containsString(ROUND_AMOUNT_MESSAGE)));
    }

    @Test
    @Tag("AC-5")
    void zeroNegativeAndWrongTypedBasePriceAreRejectedNamingBasePrice() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        for (String rawJson : List.of(
                "{\"firstName\":\"A\",\"role\":\"BATSMAN\",\"basePrice\":0}",
                "{\"firstName\":\"A\",\"role\":\"BATSMAN\",\"basePrice\":-1000}",
                "{\"firstName\":\"A\",\"role\":\"BATSMAN\",\"basePrice\":\"2000\"}",
                "{\"firstName\":\"A\",\"role\":\"BATSMAN\",\"basePrice\":2000.5}",
                "{\"firstName\":\"A\",\"role\":\"BATSMAN\",\"basePrice\":99999999999999999999}")) {
            given().auth().oauth2(token)
                    .contentType(ContentType.JSON)
                    .body(rawJson)
                    .post(playersPath(auctionId))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("basePrice"));
        }
    }

    // ------------------------------------------------------------------ AC-21 (one phone per auction)

    @Test
    @Tag("AC-21")
    @Tag("AC-2")
    void duplicatePhoneInSameAuctionIs409AndClearingOrDeletingOrAnotherAuctionAllowsReuse() {
        String token = registerAuctioneer();
        String auctionA = createAuctionId(token, validCreateBody());
        String auctionB = createAuctionId(token, validCreateBody());

        // P1 with phone 9876543210
        Response p1Resp = createPlayer(token, auctionA, validPlayerBody());
        long p1Id = ((Number) p1Resp.path("id")).longValue();

        // Adding another player with the same phone -> 409 PLAYER_ALREADY_IN_AUCTION, nothing created
        Map<String, Object> dupPhone = validPlayerBody();
        dupPhone.put("firstName", "Virat");
        postPlayer(token, auctionA, dupPhone)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_ALREADY_IN_AUCTION"))
                .body("requestId", notNullValue());
        listPlayers(token, auctionA).then().statusCode(200).body("$", hasSize(1));

        // Same phone in another of A's auctions -> 201
        postPlayer(token, auctionB, validPlayerBody()).then().statusCode(201).body("phone", equalTo("9876543210"));

        // P2 with phone 9123456780
        Map<String, Object> p2Body = validPlayerBody();
        p2Body.put("firstName", "Shubman");
        p2Body.put("phone", "9123456780");
        long p2Id = createPlayerId(token, auctionA, p2Body);

        // Editing P2's phone to P1's phone -> 409 PLAYER_ALREADY_IN_AUCTION, P2 keeps phone & version 0
        Map<String, Object> p2Conflict = editPlayerBody(p2Body, 0);
        p2Conflict.put("phone", "9876543210");
        putPlayer(token, auctionA, p2Id, p2Conflict)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_ALREADY_IN_AUCTION"))
                .body("requestId", notNullValue());
        getPlayer(token, auctionA, p2Id)
                .then()
                .statusCode(200)
                .body("phone", equalTo("9123456780"))
                .body("version", equalTo(0));

        // Editing P1 keeping its own phone 9876543210 -> 200
        Map<String, Object> p1Keep = editPlayerBody(validPlayerBody(), 0);
        p1Keep.put("firstName", "Rohit Updated");
        putPlayer(token, auctionA, p1Id, p1Keep)
                .then()
                .statusCode(200)
                .body("phone", equalTo("9876543210"))
                .body("version", equalTo(1));

        // Clearing P1's phone frees 9876543210 for a new player
        Map<String, Object> p1Clear = editPlayerBody(validPlayerBody(), 1);
        p1Clear.put("phone", null);
        putPlayer(token, auctionA, p1Id, p1Clear)
                .then()
                .statusCode(200)
                .body("phone", nullValue())
                .body("version", equalTo(2));

        long p3Id = createPlayerId(token, auctionA, validPlayerBody()); // reuses 9876543210 -> 201

        // Deleting P3 frees 9876543210 again
        deletePlayer(token, auctionA, p3Id).then().statusCode(204);
        postPlayer(token, auctionA, validPlayerBody())
                .then()
                .statusCode(201)
                .body("phone", equalTo("9876543210"));
    }

    @Test
    @Tag("AC-21")
    void twoConcurrentAddsWithSamePhoneYieldExactlyOne201AndOne409AcrossTenRounds() throws Exception {
        // Fixtures note: reuse A's single access token for all concurrent requests
        String token = registerAuctioneer();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createAuctionId(token, validCreateBody());
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);

                Map<String, Object> body1 = validPlayerBody();
                body1.put("firstName", "PlayerA" + round);
                body1.put("phone", "9000000001");

                Map<String, Object> body2 = validPlayerBody();
                body2.put("firstName", "PlayerB" + round);
                body2.put("phone", "9000000001");

                Callable<Response> task1 = () -> {
                    ready.countDown();
                    start.await();
                    return postPlayer(token, auctionId, body1);
                };
                Callable<Response> task2 = () -> {
                    ready.countDown();
                    start.await();
                    return postPlayer(token, auctionId, body2);
                };

                Future<Response> f1 = pool.submit(task1);
                Future<Response> f2 = pool.submit(task2);
                ready.await();
                start.countDown();

                List<Response> responses = List.of(f1.get(), f2.get());
                List<Integer> statuses =
                        responses.stream().map(Response::statusCode).sorted().toList();
                assertThat(statuses)
                        .as("round %d statuses", round)
                        .containsExactly(201, 409);

                Response loser = responses.stream()
                        .filter(r -> r.statusCode() == 409)
                        .findFirst()
                        .orElseThrow();
                loser.then()
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("PLAYER_ALREADY_IN_AUCTION"))
                        .body("requestId", notNullValue());

                listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
