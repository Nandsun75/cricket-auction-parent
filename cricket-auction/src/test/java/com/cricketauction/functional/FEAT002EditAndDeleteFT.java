package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.ROUND_AMOUNT_MESSAGE;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.pastInstant;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.slabCreateBody;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-002 AC-26..AC-31 & BR-18: editing DRAFT auctions, optimistic locking and concurrent PUTs,
 * start-time edits, edit validation, ownership / not-found / auth check order, and deleting DRAFT auctions.
 */
@Tag("FEAT-002")
class FEAT002EditAndDeleteFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-26 (edit happy path)

    @Test
    @Tag("AC-26")
    void ownerEditsDraftAuctionAndIncrementsVersionAndUpdatedAt() {
        String token = registerAuctioneer();
        Response created = createAuction(token, validCreateBody());
        String id = created.path("id");
        int v = created.path("version");
        Instant createdAt = Instant.parse(created.path("createdAt"));

        // Ensure wall-clock updatedAt advances strictly past createdAt
        sleepMillis(50);

        Instant newStart = futureInstant(5, ChronoUnit.DAYS);
        Map<String, Object> update = editBody(validCreateBody("Premier League Updated", newStart), v);
        update.put("budgetPerTeam", 200_000L);
        update.put("minPlayersPerTeam", 12);
        update.put("maxPlayersPerTeam", 18);
        update.put("minBid", 5_000L);
        update.put("bidIncrement", 1_000L);

        Response edited = putAuction(token, id, update);
        edited.then()
                .statusCode(200)
                .body("id", equalTo(id))
                .body("name", equalTo("Premier League Updated"))
                .body("status", equalTo("DRAFT"))
                .body("budgetPerTeam", equalTo(200_000))
                .body("minPlayersPerTeam", equalTo(12))
                .body("maxPlayersPerTeam", equalTo(18))
                .body("minBid", equalTo(5_000))
                .body("bidIncrement", equalTo(1_000))
                .body("version", equalTo(v + 1))
                .body("canManage", equalTo(true));

        Instant editedCreatedAt = Instant.parse(edited.path("createdAt"));
        Instant editedUpdatedAt = Instant.parse(edited.path("updatedAt"));
        assertThat(editedCreatedAt).isEqualTo(createdAt);
        assertThat(editedUpdatedAt).isAfter(createdAt);
        assertThat(Instant.parse(edited.path("timing.scheduledStartAt"))).isEqualTo(newStart);

        // Following GET returns the exact same state
        Response fetched = getAuction(token, id);
        fetched.then()
                .statusCode(200)
                .body("name", equalTo("Premier League Updated"))
                .body("budgetPerTeam", equalTo(200_000))
                .body("minPlayersPerTeam", equalTo(12))
                .body("maxPlayersPerTeam", equalTo(18))
                .body("minBid", equalTo(5_000))
                .body("bidIncrement", equalTo(1_000))
                .body("version", equalTo(v + 1));
        assertThat(Instant.parse(fetched.path("updatedAt"))).isEqualTo(editedUpdatedAt);
    }

    // ------------------------------------------------------------------ AC-27 (optimistic locking & concurrency)

    @Test
    @Tag("AC-27")
    void staleOrFutureVersionReturns409ConcurrentUpdateAndChangesNothing() {
        String token = registerAuctioneer();
        Map<String, Object> base = validCreateBody();
        String id = createAuctionId(token, base);

        // Advance to version 1
        Map<String, Object> v0Edit = editBody(base, 0);
        v0Edit.put("name", "Version One Name");
        putAuction(token, id, v0Edit).then().statusCode(200).body("version", equalTo(1));

        // Stale version v - 1 (= 0)
        Map<String, Object> stale = editBody(base, 0);
        stale.put("name", "Stale Attempt");
        putAuction(token, id, stale)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("CONCURRENT_UPDATE"))
                .body("requestId", notNullValue());

        // Future version v + 1 (= 2)
        Map<String, Object> futureVersion = editBody(base, 2);
        futureVersion.put("name", "Future Version Attempt");
        putAuction(token, id, futureVersion)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("CONCURRENT_UPDATE"));

        // Auction remains at version 1 with "Version One Name"
        getAuction(token, id)
                .then()
                .statusCode(200)
                .body("name", equalTo("Version One Name"))
                .body("version", equalTo(1));
    }

    @Test
    @Tag("AC-27")
    void twoConcurrentPutsWithSameVersionProduceExactlyOne200AndOne409() throws Exception {
        // Fixtures note: reuse A's single login access token for concurrent requests (never a second login)
        String token = registerAuctioneer();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 5; round++) {
                Map<String, Object> initial = validCreateBody("Race Cup " + round, futureInstant(2, ChronoUnit.DAYS));
                String id = createAuctionId(token, initial);

                Map<String, Object> editA = editBody(initial, 0);
                editA.put("name", "Winner A " + round);
                Map<String, Object> editB = editBody(initial, 0);
                editB.put("name", "Winner B " + round);

                CountDownLatch go = new CountDownLatch(1);
                Callable<Response> taskA = () -> {
                    go.await();
                    return putAuction(token, id, editA);
                };
                Callable<Response> taskB = () -> {
                    go.await();
                    return putAuction(token, id, editB);
                };
                Future<Response> fA = pool.submit(taskA);
                Future<Response> fB = pool.submit(taskB);
                go.countDown();

                List<Response> results = List.of(fA.get(), fB.get());
                List<Response> wins = results.stream().filter(r -> r.statusCode() == 200).toList();
                List<Response> conflicts = results.stream().filter(r -> r.statusCode() == 409).toList();

                assertThat(wins).as("round %d: exactly one 200", round).hasSize(1);
                assertThat(conflicts).as("round %d: exactly one 409", round).hasSize(1);
                conflicts.get(0).then()
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("CONCURRENT_UPDATE"))
                        .body("requestId", notNullValue());

                String winningName = wins.get(0).path("name");
                wins.get(0).then().body("version", equalTo(1));
                getAuction(token, id).then()
                        .statusCode(200)
                        .body("name", equalTo(winningName))
                        .body("version", equalTo(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ AC-28 (start time on edit; past kept unchanged in DelayTimingFT)

    @Test
    @Tag("AC-28")
    void editRejectsPastNewStartTimeAndAllowsMovingEarlierOrLaterInFuture() {
        String token = registerAuctioneer();
        Instant initialStart = futureInstant(4, ChronoUnit.DAYS);
        Map<String, Object> initial = validCreateBody("Time Edit Cup", initialStart);
        String id = createAuctionId(token, initial);

        // Changing to past -> 400 START_TIME_NOT_IN_FUTURE, unchanged
        Map<String, Object> pastEdit = editBody(initial, 0);
        pastEdit.put("scheduledStartAt", pastInstant(1, ChronoUnit.MINUTES).toString());
        putAuction(token, id, pastEdit)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("START_TIME_NOT_IN_FUTURE"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        Response unchanged = getAuction(token, id);
        unchanged.then().statusCode(200).body("version", equalTo(0));
        assertThat(Instant.parse(unchanged.path("timing.scheduledStartAt"))).isEqualTo(initialStart);

        // Earlier future time -> 200
        Instant earlierFuture = futureInstant(2, ChronoUnit.DAYS);
        Map<String, Object> earlierEdit = editBody(initial, 0);
        earlierEdit.put("scheduledStartAt", earlierFuture.toString());
        Response resEarlier = putAuction(token, id, earlierEdit);
        resEarlier.then().statusCode(200).body("version", equalTo(1));
        assertThat(Instant.parse(resEarlier.path("timing.scheduledStartAt"))).isEqualTo(earlierFuture);

        // Later future time with +05:30 offset -> 200 normalized to UTC Z
        Instant laterFuture = futureInstant(10, ChronoUnit.DAYS);
        String laterIst = DateTimeFormatter.ISO_OFFSET_DATE_TIME
                .format(laterFuture.atOffset(ZoneOffset.ofHoursMinutes(5, 30)));
        Map<String, Object> laterEdit = editBody(initial, 1);
        laterEdit.put("scheduledStartAt", laterIst);
        Response resLater = putAuction(token, id, laterEdit);
        resLater.then().statusCode(200).body("version", equalTo(2)).body("timing.scheduledStartAt", endsWith("Z"));
        assertThat(Instant.parse(resLater.path("timing.scheduledStartAt"))).isEqualTo(laterFuture);
    }

    // ------------------------------------------------------------------ AC-29 (edit validation)

    @Test
    @Tag("AC-29")
    void editValidationFailuresNameTheFailingFieldAndLeaveAuctionUnchanged() {
        String token = registerAuctioneer();
        Map<String, Object> initial = validCreateBody();
        String id = createAuctionId(token, initial);

        // maxPlayersPerTeam = 31
        Map<String, Object> badMax = editBody(initial, 0);
        badMax.put("maxPlayersPerTeam", 31);
        putAuction(token, id, badMax).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("maxPlayersPerTeam"));

        // minBid = 8,000 (above 7% of 100,000)
        Map<String, Object> highMinBid = editBody(initial, 0);
        highMinBid.put("minBid", 8_000L);
        putAuction(token, id, highMinBid).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("minBid"));

        // minBid = 2,500 (not round)
        Map<String, Object> nonRoundMinBid = editBody(initial, 0);
        nonRoundMinBid.put("minBid", 2_500L);
        putAuction(token, id, nonRoundMinBid).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[?(@.field == 'minBid')].message", hasItem(containsString(ROUND_AMOUNT_MESSAGE)));

        // bidIncrement = 1,600 (not round)
        Map<String, Object> nonRoundIncrement = editBody(initial, 0);
        nonRoundIncrement.put("bidIncrement", 1_600L);
        putAuction(token, id, nonRoundIncrement).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[?(@.field == 'bidIncrement')].message", hasItem(containsString(ROUND_AMOUNT_MESSAGE)));

        // budgetPerTeam = 999
        Map<String, Object> lowBudget = editBody(initial, 0);
        lowBudget.put("budgetPerTeam", 999L);
        putAuction(token, id, lowBudget).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));

        // Missing version
        putAuction(token, id, initial).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        // Negative version (BR-13: version >= 0)
        putAuction(token, id, editBody(initial, -1)).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        // Blank name
        Map<String, Object> blankName = editBody(initial, 0);
        blankName.put("name", "   ");
        putAuction(token, id, blankName).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        // Cross-field: budget < min * minBid
        Map<String, Object> tooManyMin = editBody(initial, 0);
        tooManyMin.put("minBid", 7_000L);
        tooManyMin.put("minPlayersPerTeam", 15);
        tooManyMin.put("maxPlayersPerTeam", 15);
        putAuction(token, id, tooManyMin).then().statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("budgetPerTeam"));

        // Nothing changed after all invalid edits
        getAuction(token, id)
                .then()
                .statusCode(200)
                .body("name", equalTo("City Premier League 2027"))
                .body("budgetPerTeam", equalTo(100_000))
                .body("minBid", equalTo(1_000))
                .body("bidIncrement", equalTo(500))
                .body("maxPlayersPerTeam", equalTo(15))
                .body("version", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-30 & BR-18 (ownership, 404, auth & check order)

    @Test
    @Tag("AC-30")
    void nonOwnerCannotEditOrDeleteAndUnknownOrUnauthenticatedRequestsFailWithCorrectOrder() {
        String tokenA = registerAuctioneer("Asha", "Rao");
        String tokenB = registerAuctioneer("Bala", "Nair");
        Map<String, Object> initial = validCreateBody();
        String id = createAuctionId(tokenA, initial);

        // Non-owner PUT -> 403 NOT_AUCTION_OWNER, unchanged
        Map<String, Object> validEdit = editBody(initial, 0);
        validEdit.put("name", "Hijacked");
        putAuction(tokenB, id, validEdit)
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("requestId", notNullValue());

        // Non-owner DELETE -> 403 NOT_AUCTION_OWNER, unchanged
        deleteAuction(tokenB, id)
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("requestId", notNullValue());

        // Still intact
        getAuction(tokenA, id).then()
                .statusCode(200)
                .body("name", equalTo("City Premier League 2027"))
                .body("version", equalTo(0));

        // Unknown 12-char id and numeric id -> 404 AUCTION_NOT_FOUND
        for (String unknown : List.of("ZZZZZZZZZZZZ", "1")) {
            putAuction(tokenA, unknown, validEdit).then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
            deleteAuction(tokenA, unknown).then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        }

        // Unauthenticated POST, PUT, DELETE -> 401 UNAUTHENTICATED
        given().contentType(ContentType.JSON).body(initial).post(AUCTIONS)
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));
        given().contentType(ContentType.JSON).body(validEdit).put(AUCTIONS + "/" + id)
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));
        given().delete(AUCTIONS + "/" + id)
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        // BR-18 check order: 401 before 415/400/404
        given().contentType("text/plain").body("{ broken").post(AUCTIONS)
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));
        given().contentType("text/plain").body("{ broken").put(AUCTIONS + "/ZZZZZZZZZZZZ")
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));
        given().delete(AUCTIONS + "/ZZZZZZZZZZZZ")
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        // BR-18 check order: 415 before 400/404
        given().auth().oauth2(tokenA).contentType("text/plain").body("{ broken").post(AUCTIONS)
                .then().statusCode(415).body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));
        given().auth().oauth2(tokenA).contentType("text/plain").body("{ broken").put(AUCTIONS + "/ZZZZZZZZZZZZ")
                .then().statusCode(415).body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));

        // BR-18 check order: 400 VALIDATION_FAILED before 404 and 403
        Map<String, Object> invalidEdit = editBody(initial, 0);
        invalidEdit.put("budgetPerTeam", 999L);
        putAuction(tokenA, "ZZZZZZZZZZZZ", invalidEdit)
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));
        putAuction(tokenB, id, invalidEdit)
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));

        // BR-18 check order: 404 before 403 (non-owner on unknown id)
        putAuction(tokenB, "ZZZZZZZZZZZZ", validEdit)
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        deleteAuction(tokenB, "ZZZZZZZZZZZZ")
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // BR-18 check order: 403 NOT_AUCTION_OWNER before 409 CONCURRENT_UPDATE
        Map<String, Object> bStaleEdit = editBody(initial, 99);
        putAuction(tokenB, id, bStaleEdit)
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));
    }

    @Test
    @Tag("AC-28")
    @Tag("AC-30")
    @Tag("EDGE")
    void putCheckOrderRunsNotFoundAndOwnershipBeforeStartTimeRangeAndStartTimeRangeBeforeConcurrentUpdate() {
        String tokenA = registerAuctioneer("Asha", "Rao");
        String tokenB = registerAuctioneer("Bala", "Nair");
        Map<String, Object> initial = validCreateBody();
        String id = createAuctionId(tokenA, initial);

        Map<String, Object> pastEdit = editBody(initial, 0);
        pastEdit.put("scheduledStartAt", pastInstant(1, ChronoUnit.MINUTES).toString());

        Map<String, Object> tooFarEdit = editBody(initial, 0);
        tooFarEdit.put("scheduledStartAt", futureInstant(366, ChronoUnit.DAYS).toString());

        // 404 AUCTION_NOT_FOUND runs before BR-7 start-time range checks on PUT
        putAuction(tokenA, "ZZZZZZZZZZZZ", pastEdit)
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        putAuction(tokenA, "ZZZZZZZZZZZZ", tooFarEdit)
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // 403 NOT_AUCTION_OWNER runs before BR-7 start-time range checks on PUT
        putAuction(tokenB, id, pastEdit)
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));
        putAuction(tokenB, id, tooFarEdit)
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // BR-7 start-time range checks run before 409 CONCURRENT_UPDATE on PUT
        Map<String, Object> stalePastEdit = editBody(initial, 99);
        stalePastEdit.put("scheduledStartAt", pastInstant(1, ChronoUnit.MINUTES).toString());
        putAuction(tokenA, id, stalePastEdit)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("START_TIME_NOT_IN_FUTURE"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        Map<String, Object> staleTooFarEdit = editBody(initial, 99);
        staleTooFarEdit.put("scheduledStartAt", futureInstant(366, ChronoUnit.DAYS).toString());
        putAuction(tokenA, id, staleTooFarEdit)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("START_TIME_TOO_FAR"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        getAuction(tokenA, id).then().statusCode(200).body("version", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-31 (delete in DRAFT)

    @Test
    @Tag("AC-31")
    void ownerDeletesDraftAuctionWithSlabsAndSubsequentRequestsReturn404() {
        String token = registerAuctioneer();
        Map<String, Object> body = slabCreateBody();
        String id = createAuctionId(token, body);

        given().auth().oauth2(token)
                .header("X-Request-Id", "ft-feat002-del-1")
                .delete(AUCTIONS + "/" + id)
                .then()
                .statusCode(204)
                .header("X-Request-Id", equalTo("ft-feat002-del-1"))
                .body(emptyOrNullString());

        // GET as owner and public -> 404
        getAuction(token, id).then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        getAuction(id).then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // List no longer contains it
        listAuctions(token).then().statusCode(200).body("items", empty()).body("totalElements", equalTo(0));

        // Second DELETE -> 404
        deleteAuction(token, id).then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // Subsequent PUT -> 404
        putAuction(token, id, editBody(body, 0)).then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    @Test
    @Tag("AC-31")
    @Tag("EDGE")
    void twoConcurrentDeletesProduceOne204AndOne404() throws Exception {
        String token = registerAuctioneer();
        String id = createAuctionId(token, slabCreateBody());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Callable<Response> task = () -> {
                go.await();
                return deleteAuction(token, id);
            };
            Future<Response> f1 = pool.submit(task);
            Future<Response> f2 = pool.submit(task);
            go.countDown();

            List<Integer> statuses = List.of(f1.get().statusCode(), f2.get().statusCode());
            assertThat(statuses).containsExactlyInAnyOrder(204, 404);
        } finally {
            pool.shutdownNow();
        }
    }
}
