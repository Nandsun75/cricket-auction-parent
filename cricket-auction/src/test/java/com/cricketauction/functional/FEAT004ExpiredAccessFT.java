package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPhoto;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-004 AC-17 & BR-1: an expired access token returns 401 UNAUTHENTICATED on every player
 * and photo endpoint, including the public GET reads, while unauthenticated GETs still succeed.
 */
@Tag("FEAT-004")
class FEAT004ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "5s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-17")
    void expiredAccessTokenIsRejectedWith401OnAllPlayerAndPhotoEndpoints() {
        Response registration = registerUser("Ravi", "Kumar", freshPhone());
        registration.then().statusCode(201).body("expiresIn", equalTo(5));
        String token = registration.path("accessToken");

        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, validPlayerBody());
        putPhoto(token, auctionId, playerId, validSmallJpeg(), "p.jpg", "image/jpeg").then().statusCode(200);

        // Deterministically expired 6 s after issue when ttl = 5 s and clock-skew = 0 s
        sleepMillis(6_000);

        // Public GET reads reject an expired token with 401 UNAUTHENTICATED
        listPlayers(token, auctionId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        getPlayer(token, auctionId, playerId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        getPhoto(token, auctionId, playerId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Public GET reads without a token still succeed
        listPlayers(auctionId).then().statusCode(200);
        getPlayer(auctionId, playerId).then().statusCode(200);
        getPhoto(auctionId, playerId).then().statusCode(200).contentType("image/jpeg");

        // Protected writes reject the expired token with 401 UNAUTHENTICATED
        postPlayer(token, auctionId, validPlayerWithoutPhone("New", null, "BATSMAN", 2_000L))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        putPlayer(token, auctionId, playerId, editPlayerBody(validPlayerBody(), 0))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        deletePlayer(token, auctionId, playerId)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        putPhoto(token, auctionId, playerId, validSmallJpeg(), "p2.jpg", "image/jpeg")
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }
}
