package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.ROUND_AMOUNT_MESSAGE;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.BUDGET_MESSAGE_100000;
import static com.cricketauction.functional.PlayerTestHelper.MIN_BID_MESSAGE_1000;
import static com.cricketauction.functional.PlayerTestHelper.createPlayer;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPhoto;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.playersPath;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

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

/**
 * FEAT-004 AC-8, AC-9, AC-10, AC-14 (writes), AC-22 & BR-12: editing AVAILABLE players with
 * optimistic locking and concurrent PUTs, validation on edit, deleting players (and their photo),
 * non-owner 403 NOT_AUCTION_OWNER, BR-12 check order, and auction settings vs player base prices.
 */
@Tag("FEAT-004")
class FEAT004PlayerEditAndDeleteFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-8 (edit & concurrency)

    @Test
    @Tag("AC-8")
    void ownerEditsPlayerAndCanClearOptionalFieldsWhileVersionAndUpdatedAtAdvance() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        Response created = createPlayer(token, auctionId, validPlayerBody());
        long playerId = ((Number) created.path("id")).longValue();
        int v = created.path("version");
        Instant createdAt = Instant.parse(created.path("createdAt"));

        sleepMillis(50);

        Map<String, Object> update = editPlayerBody(validPlayerBody(), v);
        update.put("firstName", "Rohit");
        update.put("lastName", "S");
        update.put("role", "ALL_ROUNDER");
        update.put("phone", "9123456780");
        update.put("basePrice", 5_000L);

        Response edited = putPlayer(token, auctionId, playerId, update);
        edited.then()
                .statusCode(200)
                .body("id", equalTo((int) playerId))
                .body("firstName", equalTo("Rohit"))
                .body("lastName", equalTo("S"))
                .body("role", equalTo("ALL_ROUNDER"))
                .body("phone", equalTo("9123456780"))
                .body("basePrice", equalTo(5_000))
                .body("status", equalTo("AVAILABLE"))
                .body("version", equalTo(v + 1));

        assertThat(Instant.parse(edited.path("createdAt"))).isEqualTo(createdAt);
        assertThat(Instant.parse(edited.path("updatedAt"))).isAfter(createdAt);

        // PUT without phone, lastName, and basePrice clears all three to null
        Map<String, Object> clearAll = Map.of("firstName", "Rohit", "role", "BATSMAN", "version", v + 1);
        putPlayer(token, auctionId, playerId, clearAll)
                .then()
                .statusCode(200)
                .body("lastName", nullValue())
                .body("phone", nullValue())
                .body("basePrice", nullValue())
                .body("version", equalTo(v + 2));

        // Explicit null for basePrice and phone also clears them
        Map<String, Object> setBack = editPlayerBody(validPlayerBody(), v + 2);
        putPlayer(token, auctionId, playerId, setBack).then().statusCode(200).body("version", equalTo(v + 3));

        Map<String, Object> explicitNulls = editPlayerBody(validPlayerBody(), v + 3);
        explicitNulls.put("lastName", null);
        explicitNulls.put("phone", null);
        explicitNulls.put("basePrice", null);
        putPlayer(token, auctionId, playerId, explicitNulls)
                .then()
                .statusCode(200)
                .body("lastName", nullValue())
                .body("phone", nullValue())
                .body("basePrice", nullValue())
                .body("version", equalTo(v + 4));
    }

    @Test
    @Tag("AC-8")
    void staleOrFutureVersionReturns409ConcurrentUpdateAndChangesNothing() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        // Advance version 0 -> 1
        Map<String, Object> v0Edit = editPlayerBody(validPlayerBody(), 0);
        v0Edit.put("firstName", "VersionOne");
        putPlayer(token, auctionId, playerId, v0Edit).then().statusCode(200).body("version", equalTo(1));

        // Stale version v - 1 (= 0)
        Map<String, Object> stale = editPlayerBody(validPlayerBody(), 0);
        stale.put("firstName", "StaleWrite");
        putPlayer(token, auctionId, playerId, stale)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("CONCURRENT_UPDATE"))
                .body("requestId", notNullValue());

        // Future version v + 1 (= 2)
        Map<String, Object> future = editPlayerBody(validPlayerBody(), 2);
        future.put("firstName", "FutureWrite");
        putPlayer(token, auctionId, playerId, future)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("CONCURRENT_UPDATE"));

        // Player unchanged at version 1
        getPlayer(token, auctionId, playerId)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("VersionOne"))
                .body("version", equalTo(1));
    }

    @Test
    @Tag("AC-8")
    void twoConcurrentPutsWithSameVersionProduceExactlyOne200AndOne409() throws Exception {
        // Fixtures note: reuse A's single access token
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        Map<String, Object> editA = editPlayerBody(validPlayerBody(), 0);
        editA.put("firstName", "WinnerA");
        Map<String, Object> editB = editPlayerBody(validPlayerBody(), 0);
        editB.put("firstName", "WinnerB");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);

            Callable<Response> t1 = () -> {
                ready.countDown();
                start.await();
                return putPlayer(token, auctionId, playerId, editA);
            };
            Callable<Response> t2 = () -> {
                ready.countDown();
                start.await();
                return putPlayer(token, auctionId, playerId, editB);
            };

            Future<Response> f1 = pool.submit(t1);
            Future<Response> f2 = pool.submit(t2);
            ready.await();
            start.countDown();

            List<Response> responses = List.of(f1.get(), f2.get());
            List<Integer> statuses =
                    responses.stream().map(Response::statusCode).sorted().toList();
            assertThat(statuses).containsExactly(200, 409);

            Response loser = responses.stream()
                    .filter(r -> r.statusCode() == 409)
                    .findFirst()
                    .orElseThrow();
            loser.then()
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("CONCURRENT_UPDATE"))
                    .body("requestId", notNullValue());

            getPlayer(token, auctionId, playerId).then().statusCode(200).body("version", equalTo(1));
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ AC-8 & AC-9 (edit validation)

    @Test
    @Tag("AC-8")
    @Tag("AC-9")
    void invalidEditValuesAreRejectedAndLeavePlayerUnchangedAndNonSettableFieldsAreIgnored() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());

        // Non-round basePrice 2,500 -> 400
        Map<String, Object> nonRound = editPlayerBody(validPlayerBody(), 0);
        nonRound.put("basePrice", 2_500L);
        putPlayer(token, auctionId, playerId, nonRound)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"))
                .body("fieldErrors[?(@.field == 'basePrice')].message", hasItem(containsString(ROUND_AMOUNT_MESSAGE)));

        // Below minBid (900) -> 400
        Map<String, Object> belowMin = editPlayerBody(validPlayerBody(), 0);
        belowMin.put("basePrice", 900L);
        putPlayer(token, auctionId, playerId, belowMin)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"))
                .body("fieldErrors[?(@.field == 'basePrice')].message", hasItem(containsString(MIN_BID_MESSAGE_1000)));

        // Above budget (200,000) -> 400
        Map<String, Object> aboveBudget = editPlayerBody(validPlayerBody(), 0);
        aboveBudget.put("basePrice", 200_000L);
        putPlayer(token, auctionId, playerId, aboveBudget)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"))
                .body("fieldErrors[?(@.field == 'basePrice')].message", hasItem(containsString(BUDGET_MESSAGE_100000)));

        // Missing firstName, role, or version -> 400 naming that field
        for (String requiredField : List.of("firstName", "role", "version")) {
            Map<String, Object> missing = editPlayerBody(validPlayerBody(), 0);
            missing.remove(requiredField);
            putPlayer(token, auctionId, playerId, missing)
                    .then()
                    .statusCode(400)
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem(requiredField));
        }

        // Negative version -> 400 naming version
        Map<String, Object> negVersion = editPlayerBody(validPlayerBody(), -1);
        putPlayer(token, auctionId, playerId, negVersion)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        // Following GET shows original basePrice 2,000 and version 0
        getPlayer(token, auctionId, playerId)
                .then()
                .statusCode(200)
                .body("basePrice", equalTo(2_000))
                .body("version", equalTo(0));

        // Sending non-settable fields ("status": "SOLD", "id": 99, "photoUrl": "x", "auctionId": "ZZZZZZZZZZZZ")
        // -> 200 and all non-settable fields ignored
        Map<String, Object> withNonSettable = editPlayerBody(validPlayerBody(), 0);
        withNonSettable.put("status", "SOLD");
        withNonSettable.put("id", 99);
        withNonSettable.put("photoUrl", "https://evil.example/x.jpg");
        withNonSettable.put("auctionId", "ZZZZZZZZZZZZ");
        withNonSettable.put("unknownExtra", "ignored");
        putPlayer(token, auctionId, playerId, withNonSettable)
                .then()
                .statusCode(200)
                .body("id", equalTo((int) playerId))
                .body("auctionId", equalTo(auctionId))
                .body("status", equalTo("AVAILABLE"))
                .body("photoUrl", nullValue())
                .body("version", equalTo(1));
    }

    // ------------------------------------------------------------------ AC-10 (delete)

    @Test
    @Tag("AC-10")
    void ownerDeletesAvailablePlayerAndItsPhotoAndSecondDeleteOrGetReturns404() {
        String token = registerAuctioneer();
        String auctionA = createAuctionId(token, validCreateBody());
        String auctionB = createAuctionId(token, validCreateBody());

        long p1 = createPlayerId(token, auctionA, validPlayerBody());
        long otherPlayer = createPlayerId(token, auctionB, validPlayerBody());
        putPhoto(token, auctionA, p1, validSmallJpeg(), "p1.jpg", "image/jpeg").then().statusCode(200);

        // Delete P1 -> 204 empty body
        deletePlayer(token, auctionA, p1).then().statusCode(204).body(emptyOrNullString());

        // Subsequent GET player, GET photo, and second DELETE all -> 404 PLAYER_NOT_FOUND
        getPlayer(token, auctionA, p1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_NOT_FOUND"));

        getPhoto(auctionA, p1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_NOT_FOUND"));

        deletePlayer(token, auctionA, p1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_NOT_FOUND"));

        // Deleting player of another auction or invalid playerId -> 404 PLAYER_NOT_FOUND
        for (Object badId : List.of(otherPlayer, "abc", 0, -1)) {
            deletePlayer(token, auctionA, badId)
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("PLAYER_NOT_FOUND"));
        }

        // Other auction's player is untouched
        getPlayer(token, auctionB, otherPlayer).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-14 (owner-only writes)

    @Test
    @Tag("AC-14")
    void nonOwnerCannotAddEditDeleteOrUploadPhotoAndNothingChanges() {
        String tokenA = registerAuctioneer("Owner", "A");
        String tokenB = registerAuctioneer("Other", "B");
        String auctionId = createAuctionId(tokenA, validCreateBody());

        long p1 = createPlayerId(tokenA, auctionId, validPlayerBody());
        byte[] originalJpeg = validSmallJpeg();
        putPhoto(tokenA, auctionId, p1, originalJpeg, "orig.jpg", "image/jpeg").then().statusCode(200);

        // B adds player -> 403 NOT_AUCTION_OWNER
        postPlayer(tokenB, auctionId, validPlayerWithoutPhone("Intruder", null, "BATSMAN", 2_000L))
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("requestId", notNullValue());

        // B edits player -> 403 NOT_AUCTION_OWNER
        Map<String, Object> editAttempt = editPlayerBody(validPlayerBody(), 0);
        editAttempt.put("firstName", "Hacked");
        putPlayer(tokenB, auctionId, p1, editAttempt)
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // B deletes player -> 403 NOT_AUCTION_OWNER
        deletePlayer(tokenB, auctionId, p1)
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // B uploads photo -> 403 NOT_AUCTION_OWNER
        putPhoto(tokenB, auctionId, p1, PlayerTestHelper.validPng(), "hack.png", "image/png")
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // Nothing changed
        listPlayers(tokenA, auctionId).then().statusCode(200).body("$", hasSize(1));
        getPlayer(tokenA, auctionId, p1)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Rohit"))
                .body("version", equalTo(0));
        Response storedPhoto = getPhoto(auctionId, p1);
        storedPhoto.then().statusCode(200).contentType("image/jpeg");
        assertThat(storedPhoto.asByteArray()).isEqualTo(originalJpeg);
    }

    // ------------------------------------------------------------------ BR-12 (check order)

    @Test
    @Tag("EDGE")
    void writeAndReadCheckOrderFollowsBR12() {
        String tokenA = registerAuctioneer("Owner", "Order");
        String tokenB = registerAuctioneer("Other", "Order");
        String auctionId = createAuctionId(tokenA, validCreateBody());

        long p1 = createPlayerId(tokenA, auctionId, validPlayerBody());
        Map<String, Object> p2Body = validPlayerBody();
        p2Body.put("firstName", "PlayerTwo");
        p2Body.put("phone", "9123456780");
        long p2 = createPlayerId(tokenA, auctionId, p2Body);

        // 1. 415 before 404 AUCTION_NOT_FOUND / 403 NOT_AUCTION_OWNER
        given().auth().oauth2(tokenB)
                .contentType("text/plain")
                .body("{}")
                .post(playersPath("ZZZZZZZZZZZZ"))
                .then()
                .statusCode(415)
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));

        // 2. 400 body validation before 404 AUCTION_NOT_FOUND and 403 NOT_AUCTION_OWNER
        Map<String, Object> badBody = validPlayerBody();
        badBody.put("firstName", "");
        postPlayer(tokenB, "ZZZZZZZZZZZZ", badBody)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"));
        postPlayer(tokenB, auctionId, badBody)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"));

        // 3. 400 PHOTO_INVALID_TYPE before 404 AUCTION_NOT_FOUND / 403 NOT_AUCTION_OWNER
        putPhoto(tokenB, "ZZZZZZZZZZZZ", 1, samplePdf(), "bad.pdf", "application/pdf")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("PHOTO_INVALID_TYPE"));

        // 4. 403 NOT_AUCTION_OWNER before basePrice range 400 (basePrice=900 is round, only fails auction minBid)
        Map<String, Object> outOfRangePrice = validPlayerWithoutPhone("Other", null, "BATSMAN", 900L);
        postPlayer(tokenB, auctionId, outOfRangePrice)
                .then()
                .statusCode(403)
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // 5. basePrice range 400 before 404 PLAYER_NOT_FOUND on PUT
        putPlayer(tokenA, auctionId, 999_999_999L, editPlayerBody(outOfRangePrice, 0))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("basePrice"));

        // 6. 404 PLAYER_NOT_FOUND before 409 CONCURRENT_UPDATE on PUT
        putPlayer(tokenA, auctionId, 999_999_999L, editPlayerBody(validPlayerWithoutPhone("X", null, "BATSMAN", 2_000L), 99))
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("PLAYER_NOT_FOUND"));

        // 7. 409 CONCURRENT_UPDATE before 409 PLAYER_ALREADY_IN_AUCTION on PUT
        // Advance p2 to version 1 first
        putPlayer(tokenA, auctionId, p2, editPlayerBody(p2Body, 0)).then().statusCode(200);
        Map<String, Object> staleAndDupPhone = editPlayerBody(p2Body, 0); // stale version 0
        staleAndDupPhone.put("phone", "9876543210"); // p1's phone
        putPlayer(tokenA, auctionId, p2, staleAndDupPhone)
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("CONCURRENT_UPDATE"));

        // 8. Reads: 401 before 404 AUCTION_NOT_FOUND -> 404 PLAYER_NOT_FOUND -> 404 PHOTO_NOT_FOUND
        given().auth().oauth2("abc.def.ghi")
                .get(PlayerTestHelper.photoPath("ZZZZZZZZZZZZ", 999))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
        getPhoto("ZZZZZZZZZZZZ", 999).then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        getPhoto(auctionId, 999_999_999L).then().statusCode(404).body("errorCode", equalTo("PLAYER_NOT_FOUND"));
        getPhoto(auctionId, p1).then().statusCode(404).body("errorCode", equalTo("PHOTO_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ AC-22 (auction settings vs player basePrices)

    @Test
    @Tag("AC-22")
    void auctionSettingsChangeRejectsOutOfRangePlayerBasePricesAndSucceedsOnceAligned() {
        String token = registerAuctioneer();
        Map<String, Object> auctionBase = validCreateBody(); // minBid 1,000, budget 100,000, min 11, max 15
        Response createdAuction = createAuction(token, auctionBase);
        String auctionId = createdAuction.path("id");
        int auctionVersion = createdAuction.path("version");

        // P1 basePrice 2,000; P2 basePrice 80,000; P3 no basePrice
        long p1 = createPlayerId(token, auctionId, validPlayerWithoutPhone("P1", null, "BATSMAN", 2_000L));
        long p2 = createPlayerId(token, auctionId, validPlayerWithoutPhone("P2", null, "BOWLER", 80_000L));
        createPlayerId(token, auctionId, validPlayerWithoutPhone("P3", null, "ALL_ROUNDER", null));

        // 1. minBid 5,000 -> 409 PLAYER_PRICES_OUT_OF_RANGE (playersBelowMinBid = 1, playersAboveBudget = 0)
        Map<String, Object> raiseMin = editBody(auctionBase, auctionVersion);
        raiseMin.put("minBid", 5_000L);
        putAuction(token, auctionId, raiseMin)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_PRICES_OUT_OF_RANGE"))
                .body("playersBelowMinBid", equalTo(1))
                .body("playersAboveBudget", equalTo(0))
                .body("requestId", notNullValue());

        // Auction unchanged at minBid 1,000 and old version
        getAuction(token, auctionId)
                .then()
                .statusCode(200)
                .body("minBid", equalTo(1_000))
                .body("version", equalTo(auctionVersion));

        // 2. budget 70,000 -> 409 (0 / 1)
        Map<String, Object> lowerBudget = editBody(auctionBase, auctionVersion);
        lowerBudget.put("budgetPerTeam", 70_000L);
        putAuction(token, auctionId, lowerBudget)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_PRICES_OUT_OF_RANGE"))
                .body("playersBelowMinBid", equalTo(0))
                .body("playersAboveBudget", equalTo(1));

        // 3. minBid 3,000 and budget 70,000 -> 409 (1 / 1)
        Map<String, Object> bothBad = editBody(auctionBase, auctionVersion);
        bothBad.put("minBid", 3_000L);
        bothBad.put("budgetPerTeam", 70_000L);
        putAuction(token, auctionId, bothBad)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_PRICES_OUT_OF_RANGE"))
                .body("playersBelowMinBid", equalTo(1))
                .body("playersAboveBudget", equalTo(1));

        // 4. minBid 2,000 (equal to P1) -> 200
        Map<String, Object> exactBoundary = editBody(auctionBase, auctionVersion);
        exactBoundary.put("minBid", 2_000L);
        int nextVersion = putAuction(token, auctionId, exactBoundary)
                .then()
                .statusCode(200)
                .body("minBid", equalTo(2_000))
                .extract()
                .path("version");

        // 5. Edit P1 to 5,000 and P2 to 50,000, then minBid 3,000 and budget 70,000 -> 200
        putPlayer(token, auctionId, p1, editPlayerBody(validPlayerWithoutPhone("P1", null, "BATSMAN", 5_000L), 0))
                .then()
                .statusCode(200);
        putPlayer(token, auctionId, p2, editPlayerBody(validPlayerWithoutPhone("P2", null, "BOWLER", 50_000L), 0))
                .then()
                .statusCode(200);

        Map<String, Object> nowValid = editBody(auctionBase, nextVersion);
        nowValid.put("minBid", 3_000L);
        nowValid.put("budgetPerTeam", 70_000L);
        putAuction(token, auctionId, nowValid)
                .then()
                .statusCode(200)
                .body("minBid", equalTo(3_000))
                .body("budgetPerTeam", equalTo(70_000));
    }

    @Test
    @Tag("AC-22")
    void auctionWithOnlyNullBasePricePlayerAllowsRaisingMinBid() {
        String token = registerAuctioneer();
        Map<String, Object> auctionBase = validCreateBody();
        String auctionId = createAuctionId(token, auctionBase);

        createPlayerId(token, auctionId, validPlayerWithoutPhone("NoBase", null, "BATSMAN", null));

        Map<String, Object> raiseMin = editBody(auctionBase, 0);
        raiseMin.put("minBid", 5_000L);
        putAuction(token, auctionId, raiseMin)
                .then()
                .statusCode(200)
                .body("minBid", equalTo(5_000));
    }
}
