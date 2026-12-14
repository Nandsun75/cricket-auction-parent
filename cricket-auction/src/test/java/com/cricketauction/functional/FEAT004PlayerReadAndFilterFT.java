package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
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
import static com.cricketauction.functional.PlayerTestHelper.validPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-004 AC-6, AC-7, AC-14 (reads), AC-15 & AC-16: player list and filters, single get,
 * public vs owner visibility of phone numbers, unknown auction 404 across all endpoints,
 * and auction delete cascade to players and photos.
 */
@Tag("FEAT-004")
class FEAT004PlayerReadAndFilterFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-6 (list & filters)

    @Test
    @Tag("AC-6")
    void emptyAuctionReturnsEmptyPlayerArray() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        listPlayers(auctionId).then().statusCode(200).body("$", hasSize(0));
        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(0));
    }

    @Test
    @Tag("AC-6")
    void listReturnsPlayersInCreationOrderAndSupportsStatusAndSoldTeamIdFilters() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        long p1 = createPlayerId(token, auctionId, validPlayerWithoutPhone("First", "One", "BATSMAN", 2_000L));
        long p2 = createPlayerId(token, auctionId, validPlayerWithoutPhone("Second", "Two", "BOWLER", 5_000L));
        long p3 = createPlayerId(token, auctionId, validPlayerWithoutPhone("Third", "Three", "ALL_ROUNDER", null));

        // Edit P1 to verify creation order is preserved (not reordered by updatedAt)
        sleepMillis(30);
        Map<String, Object> editP1 = editPlayerBody(validPlayerWithoutPhone("FirstEdited", "One", "BATSMAN", 2_000L), 0);
        putPlayer(token, auctionId, p1, editP1).then().statusCode(200);

        Response all = listPlayers(token, auctionId);
        all.then()
                .statusCode(200)
                .body("$", hasSize(3))
                .body("[0].id", equalTo((int) p1))
                .body("[1].id", equalTo((int) p2))
                .body("[2].id", equalTo((int) p3))
                .body("[0].firstName", equalTo("FirstEdited"))
                .body("[1].firstName", equalTo("Second"))
                .body("[2].firstName", equalTo("Third"))
                .body("[0]", not(hasKey("soldPrice")))
                .body("[0]", not(hasKey("soldTeamId")))
                .body("[0]", not(hasKey("soldAt")));

        // ?status=AVAILABLE -> all three
        given().queryParam("status", "AVAILABLE")
                .get(playersPath(auctionId))
                .then()
                .statusCode(200)
                .body("$", hasSize(3));

        // ?status=SOLD, UNSOLD, IN_BIDDING -> []
        for (String status : List.of("SOLD", "UNSOLD", "IN_BIDDING")) {
            given().queryParam("status", status)
                    .get(playersPath(auctionId))
                    .then()
                    .statusCode(200)
                    .body("$", hasSize(0));
        }

        // Repeatable ?status=AVAILABLE&status=UNSOLD -> all three
        given().queryParam("status", "AVAILABLE")
                .queryParam("status", "UNSOLD")
                .get(playersPath(auctionId))
                .then()
                .statusCode(200)
                .body("$", hasSize(3));

        // ?soldTeamId=1 -> [] (independent of FEAT-003; nothing sold in DRAFT)
        given().queryParam("soldTeamId", 1)
                .get(playersPath(auctionId))
                .then()
                .statusCode(200)
                .body("$", hasSize(0));

        // Filters combine by AND: ?status=AVAILABLE&soldTeamId=1 -> []
        given().queryParam("status", "AVAILABLE")
                .queryParam("soldTeamId", 1)
                .get(playersPath(auctionId))
                .then()
                .statusCode(200)
                .body("$", hasSize(0));
    }

    @ParameterizedTest
    @Tag("AC-6")
    @ValueSource(strings = {"FOO", "available", "sold", "in_bidding"})
    void invalidStatusFilterReturns400NamingStatus(String badStatus) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        given().queryParam("status", badStatus)
                .get(playersPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("status"));
    }

    @ParameterizedTest
    @Tag("AC-6")
    @ValueSource(strings = {"abc", "0", "-1", "99999999999999999999"})
    void invalidSoldTeamIdFilterReturns400NamingSoldTeamId(String badTeamId) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        given().queryParam("soldTeamId", badTeamId)
                .get(playersPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("soldTeamId"));
    }

    // ------------------------------------------------------------------ AC-7 (single get)

    @Test
    @Tag("AC-7")
    void getPlayerReturnsPlayerAndUnknownCrossAuctionOrMalformedPlayerIdReturns404() {
        String token = registerAuctioneer();
        String auctionA = createAuctionId(token, validCreateBody());
        String auctionB = createAuctionId(token, validCreateBody());

        long p1 = createPlayerId(token, auctionA, validPlayerBody());
        long otherAuctionPlayer = createPlayerId(token, auctionB, validPlayerBody());

        // Happy path (owner)
        getPlayer(token, auctionA, p1)
                .then()
                .statusCode(200)
                .body("id", equalTo((int) p1))
                .body("auctionId", equalTo(auctionA))
                .body("firstName", equalTo("Rohit"))
                .body("lastName", equalTo("Sharma"))
                .body("role", equalTo("BATSMAN"))
                .body("phone", equalTo("9876543210"))
                .body("basePrice", equalTo(2_000))
                .body("status", equalTo("AVAILABLE"))
                .body("photoUrl", nullValue())
                .body("version", equalTo(0));

        // Unknown id, player id of another auction, abc, 0, -1 -> 404 PLAYER_NOT_FOUND
        for (Object badId : List.of(999_999_999L, otherAuctionPlayer, "abc", 0, -1)) {
            getPlayer(auctionA, badId)
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("PLAYER_NOT_FOUND"))
                    .body("requestId", notNullValue());
        }
    }

    // ------------------------------------------------------------------ AC-14 (public reads vs owner reads)

    @Test
    @Tag("AC-14")
    void publicAndNonOwnerReadsReturnSameDataWithoutPhoneKeyWhileOwnerSeesPhone() {
        String tokenA = registerAuctioneer("Owner", "One");
        String tokenB = registerAuctioneer("Viewer", "Two");
        String auctionId = createAuctionId(tokenA, validCreateBody());

        long withPhoneId = createPlayerId(tokenA, auctionId, validPlayerBody());
        long withoutPhoneId = createPlayerId(
                tokenA, auctionId, validPlayerWithoutPhone("Jasprit", "Bumrah", "BOWLER", 5_000L));

        byte[] jpeg = validSmallJpeg();
        putPhoto(tokenA, auctionId, withPhoneId, jpeg, "rohit.jpg", "image/jpeg").then().statusCode(200);

        // Owner A sees phone key (value for P1, null for P2)
        listPlayers(tokenA, auctionId)
                .then()
                .statusCode(200)
                .body("$", hasSize(2))
                .body("[0].phone", equalTo("9876543210"))
                .body("[1]", hasKey("phone"))
                .body("[1].phone", nullValue());

        getPlayer(tokenA, auctionId, withPhoneId)
                .then()
                .statusCode(200)
                .body("phone", equalTo("9876543210"))
                .body("photoUrl", equalTo("/api/v1/auctions/" + auctionId + "/players/" + withPhoneId + "/photo"));

        // Unauthenticated caller: same data, NO phone key on either player
        listPlayers(auctionId)
                .then()
                .statusCode(200)
                .body("$", hasSize(2))
                .body("[0].firstName", equalTo("Rohit"))
                .body("[0].photoUrl", equalTo("/api/v1/auctions/" + auctionId + "/players/" + withPhoneId + "/photo"))
                .body("[0]", not(hasKey("phone")))
                .body("[1]", not(hasKey("phone")));

        getPlayer(auctionId, withPhoneId)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Rohit"))
                .body("basePrice", equalTo(2_000))
                .body("$", not(hasKey("phone")));

        getPlayer(auctionId, withoutPhoneId)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Jasprit"))
                .body("$", not(hasKey("phone")));

        // Logged-in non-owner B: same data, NO phone key
        listPlayers(tokenB, auctionId)
                .then()
                .statusCode(200)
                .body("$", hasSize(2))
                .body("[0]", not(hasKey("phone")))
                .body("[1]", not(hasKey("phone")));

        getPlayer(tokenB, auctionId, withPhoneId)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Rohit"))
                .body("$", not(hasKey("phone")));

        // Both unauthenticated and user B can fetch the photo publicly
        Response publicPhoto = getPhoto(auctionId, withPhoneId);
        publicPhoto.then().statusCode(200).contentType("image/jpeg");
        assertThat(publicPhoto.asByteArray()).isEqualTo(jpeg);

        Response userBPhoto = getPhoto(tokenB, auctionId, withPhoneId);
        userBPhoto.then().statusCode(200).contentType("image/jpeg");
        assertThat(userBPhoto.asByteArray()).isEqualTo(jpeg);
    }

    // ------------------------------------------------------------------ AC-15 (unknown auction id)

    @ParameterizedTest
    @Tag("AC-15")
    @ValueSource(strings = {"AbCdEf123456", "1"})
    void unknownAuctionIdReturns404AuctionNotFoundOnEveryPlayerAndPhotoEndpoint(String unknownAuctionId) {
        String token = registerAuctioneer();

        listPlayers(unknownAuctionId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"))
                .body("requestId", notNullValue());

        getPlayer(unknownAuctionId, 1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        getPhoto(unknownAuctionId, 1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        postPlayer(token, unknownAuctionId, validPlayerBody())
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        putPlayer(token, unknownAuctionId, 1, editPlayerBody(validPlayerBody(), 0))
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        deletePlayer(token, unknownAuctionId, 1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        putPhoto(token, unknownAuctionId, 1, validSmallJpeg(), "p.jpg", "image/jpeg")
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ AC-16 (auction delete cascade)

    @Test
    @Tag("AC-16")
    void deletingDraftAuctionRemovesItsPlayersAndPhotosAndSubsequentReadsReturn404AuctionNotFound() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        long p1 = createPlayerId(token, auctionId, validPlayerWithoutPhone("Rohit", "Sharma", "BATSMAN", 2_000L));
        createPlayerId(token, auctionId, validPlayerWithoutPhone("Virat", "Kohli", "BATSMAN", 5_000L));

        String photoUrl = putPhoto(token, auctionId, p1, validSmallJpeg(), "rohit.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .extract()
                .path("photoUrl");
        given().get(photoUrl).then().statusCode(200).contentType("image/jpeg");

        // Delete the DRAFT auction (FEAT-002)
        deleteAuction(token, auctionId).then().statusCode(204);

        listPlayers(auctionId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        getPlayer(auctionId, p1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        given().get(photoUrl)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }
}
