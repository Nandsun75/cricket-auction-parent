package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.PUBLIC_ID_REGEX;
import static com.cricketauction.functional.AuctionTestHelper.ROUND_AMOUNT_MESSAGE;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.pastInstant;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-002 AC-1..AC-11 & AC-32: creating auctions, field validation, boundaries, round amounts,
 * start-time window, duplicates, city removal, and 12-character public ids.
 */
@Tag("FEAT-002")
class FEAT002AuctionCreateFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1 (happy path)

    @Test
    @Tag("AC-1")
    void auctioneerCreatesDraftAuctionWithContractFieldsAndLocationHeader() {
        String token = registerAuctioneer();
        Instant start = futureInstant(1, ChronoUnit.DAYS);
        Map<String, Object> body = validCreateBody("City Premier League 2027", start);

        Response response = given().auth().oauth2(token)
                .header("X-Request-Id", "ft-feat002-create-1")
                .contentType(ContentType.JSON)
                .body(body)
                .post(AUCTIONS);

        response.then()
                .statusCode(201)
                .header("X-Request-Id", equalTo("ft-feat002-create-1"))
                .body("id", matchesPattern(PUBLIC_ID_REGEX))
                .body("name", equalTo("City Premier League 2027"))
                .body("status", equalTo("DRAFT"))
                .body("budgetPerTeam", equalTo(100_000))
                .body("minPlayersPerTeam", equalTo(11))
                .body("maxPlayersPerTeam", equalTo(15))
                .body("minBid", equalTo(1_000))
                .body("bidIncrement", equalTo(500))
                .body("bidSlabs", empty())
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
                .body("$", not(hasKey("startedAt")))
                .body("$", not(hasKey("completedAt")))
                .body("$", not(hasKey("city")));

        String id = response.path("id");
        String location = response.getHeader("Location");
        assertThat(location, matchesPattern("^(https?://[^/]+)?/api/v1/auctions/[A-Za-z0-9]{12}$"));
        assertThat(location).endsWith("/api/v1/auctions/" + id);
        assertThat(Instant.parse(response.path("timing.scheduledStartAt"))).isEqualTo(start);
    }

    // ------------------------------------------------------------------ AC-2 (city removed, rev5)

    @Test
    @Tag("AC-2")
    void cityFieldIsIgnoredOnCreateAndNeverAppearsInCreateGetOrList() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("city", "Hyderabad");

        Response created = postAuction(token, body);
        created.then()
                .statusCode(201)
                .body("$", not(hasKey("city")));

        String id = created.path("id");
        getAuction(token, id).then()
                .statusCode(200)
                .body("$", not(hasKey("city")));

        listAuctions(token).then()
                .statusCode(200)
                .body("items.size()", equalTo(1))
                .body("items[0]", not(hasKey("city")));
    }

    // ------------------------------------------------------------------ AC-3 (start time)

    @Test
    @Tag("AC-3")
    void startTimeInThePastIsRejectedAndCreatesNothing() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody("Past Cup", pastInstant(1, ChronoUnit.MINUTES));

        given().auth().oauth2(token)
                .header("X-Request-Id", "ft-feat002-past-1")
                .contentType(ContentType.JSON)
                .body(body)
                .post(AUCTIONS)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .header("X-Request-Id", equalTo("ft-feat002-past-1"))
                .body("errorCode", equalTo("START_TIME_NOT_IN_FUTURE"))
                .body("requestId", equalTo("ft-feat002-past-1"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-3")
    void startTimeTwoMinutesInTheFutureIsAccepted() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody("Soon Cup", futureInstant(2, ChronoUnit.MINUTES));

        postAuction(token, body).then().statusCode(201);
    }

    @ParameterizedTest
    @Tag("AC-3")
    @ValueSource(strings = {"2026-12-20T13:30:00", "2026-12-20", "not-a-timestamp", ""})
    void startTimeWithoutOffsetOrMalformedIsValidationFailed(String badStart) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("scheduledStartAt", badStart);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));
    }

    @Test
    @Tag("AC-3")
    void numericStartTimeIsValidationFailedNamingScheduledStartAt() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("scheduledStartAt", 1766237400L);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));
    }

    @Test
    @Tag("AC-3")
    void startTimeWithPositiveOffsetIsNormalizedToUtc() {
        String token = registerAuctioneer();
        Instant expectedUtc = futureInstant(30, ChronoUnit.DAYS);
        String withIstOffset = DateTimeFormatter.ISO_OFFSET_DATE_TIME
                .format(expectedUtc.atOffset(ZoneOffset.ofHoursMinutes(5, 30)));

        Map<String, Object> body = validCreateBody();
        body.put("scheduledStartAt", withIstOffset);

        Response created = postAuction(token, body);
        created.then()
                .statusCode(201)
                .body("timing.scheduledStartAt", endsWith("Z"));
        assertThat(Instant.parse(created.path("timing.scheduledStartAt"))).isEqualTo(expectedUtc);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void startTimeWithNegativeOffsetIsNormalizedToUtc() {
        String token = registerAuctioneer();
        Instant expectedUtc = futureInstant(15, ChronoUnit.DAYS);
        String withNegativeOffset = DateTimeFormatter.ISO_OFFSET_DATE_TIME
                .format(expectedUtc.atOffset(ZoneOffset.ofHours(-5)));

        Map<String, Object> body = validCreateBody();
        body.put("scheduledStartAt", withNegativeOffset);

        Response created = postAuction(token, body);
        created.then()
                .statusCode(201)
                .body("timing.scheduledStartAt", endsWith("Z"));
        assertThat(Instant.parse(created.path("timing.scheduledStartAt"))).isEqualTo(expectedUtc);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void fieldValidationRunsBeforeStartTimeInFutureCheck() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody("   ", pastInstant(1, ChronoUnit.MINUTES));

        // BR-7: start time range rules run only when every BR-6 field rule passes.
        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));
    }

    // ------------------------------------------------------------------ AC-4 (365 days ceiling)

    @Test
    @Tag("AC-4")
    void startTimeJustWithin365DaysIsAccepted() {
        String token = registerAuctioneer();
        Instant withinLimit = Instant.now().plus(365, ChronoUnit.DAYS).minus(1, ChronoUnit.HOURS)
                .truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> body = validCreateBody("Year Ahead Cup", withinLimit);

        postAuction(token, body).then().statusCode(201);
    }

    @Test
    @Tag("AC-4")
    void startTimeBeyond365DaysIsRejectedOnCreateAndCreatesNothing() {
        String token = registerAuctioneer();
        Instant beyondLimit = Instant.now().plus(365, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS)
                .truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> body = validCreateBody("Too Far Cup", beyondLimit);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("START_TIME_TOO_FAR"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-4")
    void changingStartTimeBeyond365DaysOnEditIsRejectedAndLeavesAuctionUnchanged() {
        String token = registerAuctioneer();
        Instant originalStart = futureInstant(10, ChronoUnit.DAYS);
        Map<String, Object> initial = validCreateBody("Editable Cup", originalStart);
        String id = createAuctionId(token, initial);

        Map<String, Object> tooFar = editBody(initial, 0);
        tooFar.put("scheduledStartAt", Instant.now().plus(366, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString());

        putAuction(token, id, tooFar)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("START_TIME_TOO_FAR"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        Response after = getAuction(token, id);
        after.then().statusCode(200).body("version", equalTo(0));
        assertThat(Instant.parse(after.path("timing.scheduledStartAt"))).isEqualTo(originalStart);
    }

    // ------------------------------------------------------------------ AC-5 (required fields & name)

    @Test
    @Tag("AC-5")
    void emptyObjectNamesExactlyTheSevenRequiredFields() {
        String token = registerAuctioneer();

        postAuction(token, Map.of())
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", containsInAnyOrder(
                        "name",
                        "scheduledStartAt",
                        "budgetPerTeam",
                        "minPlayersPerTeam",
                        "maxPlayersPerTeam",
                        "minBid",
                        "bidIncrement"));
    }

    @ParameterizedTest
    @Tag("AC-5")
    @ValueSource(strings = {"", "   ", "\t\n  "})
    void blankNameIsRejected(String blankName) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("name", blankName);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));
    }

    @Test
    @Tag("AC-5")
    void nameOf101CharactersIsRejected() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("name", "a".repeat(101));

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));
    }

    @Test
    @Tag("AC-5")
    void nameOf100CharactersAndPadded100CharactersAreAcceptedAndTrimmed() {
        String token = registerAuctioneer();
        String exact100 = "A".repeat(100);

        Map<String, Object> exactBody = validCreateBody();
        exactBody.put("name", exact100);
        postAuction(token, exactBody)
                .then()
                .statusCode(201)
                .body("name", equalTo(exact100));

        Map<String, Object> paddedBody = validCreateBody();
        paddedBody.put("name", " " + exact100 + " ");
        Response padded = postAuction(token, paddedBody);
        padded.then()
                .statusCode(201)
                .body("name", equalTo(exact100));

        getAuction(token, padded.path("id"))
                .then()
                .statusCode(200)
                .body("name", equalTo(exact100));
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void singleCharacterAndUnicodeEmojiNamesAreAccepted() {
        String token = registerAuctioneer();

        Map<String, Object> oneChar = validCreateBody();
        oneChar.put("name", "X");
        postAuction(token, oneChar).then().statusCode(201).body("name", equalTo("X"));

        Map<String, Object> unicode = validCreateBody();
        unicode.put("name", "  🏏 प्रीमियर लीग 2027  ");
        postAuction(token, unicode).then().statusCode(201).body("name", equalTo("🏏 प्रीमियर लीग 2027"));
    }

    // ------------------------------------------------------------------ AC-6 (budget)

    @Test
    @Tag("AC-6")
    void validBudgetBoundariesAndNonRoundBudgetAreAccepted() {
        String token = registerAuctioneer();

        Map<String, Object> minBudget = validCreateBody();
        minBudget.put("budgetPerTeam", 1_000L);
        minBudget.put("minPlayersPerTeam", 1);
        minBudget.put("maxPlayersPerTeam", 1);
        minBudget.put("minBid", 1L);
        minBudget.put("bidIncrement", 1L);
        postAuction(token, minBudget).then().statusCode(201).body("budgetPerTeam", equalTo(1_000));

        Map<String, Object> maxBudget = validCreateBody();
        maxBudget.put("budgetPerTeam", 1_000_000_000L);
        maxBudget.put("minBid", 100L);
        maxBudget.put("bidIncrement", 1_000_000L);
        postAuction(token, maxBudget).then().statusCode(201).body("budgetPerTeam", equalTo(1_000_000_000));

        Map<String, Object> nonRoundBudget = validCreateBody();
        nonRoundBudget.put("budgetPerTeam", 123_456L);
        nonRoundBudget.put("minBid", 100L);
        nonRoundBudget.put("bidIncrement", 500L);
        postAuction(token, nonRoundBudget).then().statusCode(201).body("budgetPerTeam", equalTo(123_456));
    }

    @ParameterizedTest
    @Tag("AC-6")
    @ValueSource(longs = {999L, 0L, -1_000L, 1_000_000_001L})
    void outOfRangeBudgetIsRejected(long badBudget) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("budgetPerTeam", badBudget);
        body.put("minPlayersPerTeam", 1);
        body.put("maxPlayersPerTeam", 1);
        body.put("minBid", 1L);
        body.put("bidIncrement", 1L);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));
    }

    // ------------------------------------------------------------------ AC-7 (players per team)

    @Test
    @Tag("AC-7")
    void validMinAndMaxPlayersBoundariesAreAccepted() {
        String token = registerAuctioneer();

        Map<String, Object> equalMinMax = validCreateBody();
        equalMinMax.put("minPlayersPerTeam", 11);
        equalMinMax.put("maxPlayersPerTeam", 11);
        postAuction(token, equalMinMax).then().statusCode(201);

        Map<String, Object> maxThirty = validCreateBody();
        maxThirty.put("minPlayersPerTeam", 11);
        maxThirty.put("maxPlayersPerTeam", 30);
        postAuction(token, maxThirty).then().statusCode(201);
    }

    @ParameterizedTest
    @Tag("AC-7")
    @ValueSource(ints = {0, -1})
    void minPlayersBelowOneIsRejected(int badMin) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("minPlayersPerTeam", badMin);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("minPlayersPerTeam"));
    }

    @Test
    @Tag("AC-7")
    void maxPlayersBelowMinOrAboveThirtyIsRejected() {
        String token = registerAuctioneer();

        Map<String, Object> maxBelowMin = validCreateBody();
        maxBelowMin.put("minPlayersPerTeam", 12);
        maxBelowMin.put("maxPlayersPerTeam", 11);
        postAuction(token, maxBelowMin)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("maxPlayersPerTeam"));

        Map<String, Object> maxTooHigh = validCreateBody();
        maxTooHigh.put("maxPlayersPerTeam", 31);
        postAuction(token, maxTooHigh)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("maxPlayersPerTeam"));
    }

    // ------------------------------------------------------------------ AC-8 (minBid)

    @ParameterizedTest
    @Tag("AC-8")
    @ValueSource(longs = {7_000L, 2_000L, 1L})
    void validRoundMinBidsWithinSevenPercentAreAccepted(long minBid) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("minBid", minBid);

        postAuction(token, body).then().statusCode(201).body("minBid", equalTo((int) minBid));
    }

    @ParameterizedTest
    @Tag("AC-8")
    @ValueSource(longs = {7_001L, 8_000L, 0L, -100L})
    void invalidOrAboveSevenPercentMinBidIsRejected(long badMinBid) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("minBid", badMinBid);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("minBid"));
    }

    @Test
    @Tag("AC-8")
    void nonRoundMinBidIsRejectedWithRoundNumberMessage() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("minBid", 2_500L);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[?(@.field == 'minBid')].message", hasItem(containsString(ROUND_AMOUNT_MESSAGE)));
    }

    @Test
    @Tag("AC-8")
    void sevenPercentCapHoldsAtMinimumBudget1000() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("budgetPerTeam", 1_000L);
        body.put("minPlayersPerTeam", 1);
        body.put("maxPlayersPerTeam", 1);
        body.put("bidIncrement", 10L);

        body.put("minBid", 70L);
        postAuction(token, body).then().statusCode(201).body("minBid", equalTo(70));

        body.put("minBid", 80L);
        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("minBid"));
    }

    // ------------------------------------------------------------------ AC-9 (bidIncrement)

    @ParameterizedTest
    @Tag("AC-9")
    @ValueSource(longs = {1L, 5_000L, 100_000L})
    void validRoundBidIncrementsUpToBudgetAreAccepted(long increment) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidIncrement", increment);

        postAuction(token, body).then().statusCode(201).body("bidIncrement", equalTo((int) increment));
    }

    @ParameterizedTest
    @Tag("AC-9")
    @ValueSource(longs = {0L, -10L, 100_001L, 200_000L})
    void outOfRangeBidIncrementIsRejected(long badIncrement) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidIncrement", badIncrement);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidIncrement"));
    }

    @ParameterizedTest
    @Tag("AC-9")
    @ValueSource(longs = {1_600L, 2_500L})
    void nonRoundBidIncrementIsRejectedWithRoundNumberMessage(long nonRound) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidIncrement", nonRound);

        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[?(@.field == 'bidIncrement')].message", hasItem(containsString(ROUND_AMOUNT_MESSAGE)));
    }

    // ------------------------------------------------------------------ AC-10 (budget >= min * minBid)

    @Test
    @Tag("AC-10")
    void budgetMustCoverMinimumSquadAtMinBid() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("budgetPerTeam", 100_000L);
        body.put("minBid", 7_000L);
        body.put("maxPlayersPerTeam", 15);

        body.put("minPlayersPerTeam", 14); // 14 * 7,000 = 98,000 <= 100,000
        postAuction(token, body).then().statusCode(201);

        body.put("minPlayersPerTeam", 15); // 15 * 7,000 = 105,000 > 100,000
        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void budgetExactlyEqualToMinPlayersTimesMinBidIsAccepted() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("budgetPerTeam", 100_000L);
        body.put("minBid", 5_000L);
        body.put("minPlayersPerTeam", 20); // 20 * 5,000 = 100,000
        body.put("maxPlayersPerTeam", 20);

        postAuction(token, body).then().statusCode(201);
    }

    // ------------------------------------------------------------------ AC-11 (duplicates allowed)

    @Test
    @Tag("AC-11")
    void duplicateNameAndStartTimeCreateTwoDistinctAuctions() {
        String token = registerAuctioneer();
        Instant sameTime = futureInstant(5, ChronoUnit.DAYS);
        Map<String, Object> body = validCreateBody("Summer Cup", sameTime);

        String id1 = createAuctionId(token, body);
        String id2 = createAuctionId(token, body);

        assertThat(id1).isNotEqualTo(id2);
        List<String> listed = listAuctions(token).then().statusCode(200).extract().path("items[*].id");
        assertThat(listed).containsExactly(id1, id2);
    }

    // ------------------------------------------------------------------ AC-32 (public id across all operations)

    @Test
    @Tag("AC-32")
    void everyAuctionIdIsDistinct12CharStringAndNoNumericIdAppearsAcrossCrud() {
        String token = registerAuctioneer();
        Map<String, Object> body1 = validCreateBody("Cup One", futureInstant(1, ChronoUnit.DAYS));
        Map<String, Object> body2 = validCreateBody("Cup Two", futureInstant(2, ChronoUnit.DAYS));

        Response c1 = createAuction(token, body1);
        Response c2 = createAuction(token, body2);

        String id1 = c1.path("id");
        String id2 = c2.path("id");
        assertThat(id1, matchesPattern(PUBLIC_ID_REGEX));
        assertThat(id2, matchesPattern(PUBLIC_ID_REGEX));
        assertThat(id1).isNotEqualTo(id2);
        assertThat(c1.getHeader("Location"), matchesPattern("^(https?://[^/]+)?/api/v1/auctions/[A-Za-z0-9]{12}$"));
        assertThat(c2.getHeader("Location"), matchesPattern("^(https?://[^/]+)?/api/v1/auctions/[A-Za-z0-9]{12}$"));
        assertThat(c1.asString()).contains("\"id\":\"" + id1 + "\"");

        Response fetched = getAuction(token, id1);
        fetched.then().statusCode(200).body("id", equalTo(id1));
        assertThat(fetched.asString()).contains("\"id\":\"" + id1 + "\"");

        Response listed = listAuctions(token);
        listed.then().statusCode(200);
        List<Object> rawIds = listed.path("items[*].id");
        assertThat(rawIds).containsExactly(id1, id2);
        for (Object rawId : rawIds) {
            assertThat(rawId).isInstanceOf(String.class);
            assertThat((String) rawId, matchesPattern(PUBLIC_ID_REGEX));
        }

        Map<String, Object> update = editBody(body1, 0);
        update.put("name", "Cup One Renamed");
        Response edited = putAuction(token, id1, update);
        edited.then().statusCode(200).body("id", equalTo(id1));
        assertThat(edited.asString()).contains("\"id\":\"" + id1 + "\"");

        deleteAuction(token, id1).then().statusCode(204);
        deleteAuction(token, id2).then().statusCode(204);
    }
}
