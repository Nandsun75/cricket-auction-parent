package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-004 AC-20 & BR-12: player cap lowered to 5 via {@code app.auction.max-players=5} —
 * concurrent adds can never exceed the cap across 10 rounds, and PLAYER_LIMIT_REACHED is checked
 * after syntax validation but before the auction-dependent basePrice range check.
 */
@Tag("FEAT-004")
class FEAT004PlayerCapConcurrencyFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void loweredPlayerCap(DynamicPropertyRegistry registry) {
        registry.add("app.auction.max-players", () -> "5");
    }

    @Test
    @Tag("AC-20")
    void fiveConcurrentAddsFromThreePlayersYieldExactlyTwo201AndThree409AcrossTenRounds() throws Exception {
        // Fixtures note: reuse A's single access token across all concurrent requests
        String token = registerAuctioneer();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createAuctionId(token, validCreateBody());

                // Seed 3 players
                for (int i = 1; i <= 3; i++) {
                    createPlayerId(token, auctionId, minimalPlayerBody("Seed" + i, "BATSMAN"));
                }

                CountDownLatch ready = new CountDownLatch(5);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Response>> futures = new ArrayList<>(5);
                for (int i = 1; i <= 5; i++) {
                    final int idx = i;
                    Callable<Response> task = () -> {
                        ready.countDown();
                        start.await();
                        return postPlayer(token, auctionId, minimalPlayerBody("Race" + idx, "BOWLER"));
                    };
                    futures.add(pool.submit(task));
                }

                ready.await();
                start.countDown();

                List<Response> responses = new ArrayList<>(5);
                for (Future<Response> f : futures) {
                    responses.add(f.get());
                }

                List<Integer> statuses =
                        responses.stream().map(Response::statusCode).sorted().toList();
                assertThat(statuses)
                        .as("round %d statuses", round)
                        .containsExactly(201, 201, 409, 409, 409);

                for (Response rejected : responses.stream().filter(r -> r.statusCode() == 409).toList()) {
                    rejected.then()
                            .contentType("application/problem+json")
                            .body("errorCode", equalTo("PLAYER_LIMIT_REACHED"))
                            .body("currentPlayers", equalTo(5))
                            .body("maxPlayers", equalTo(5))
                            .body("requestId", notNullValue());
                }

                listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(5));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Tag("AC-20")
    @Tag("EDGE")
    void atCapPlayerLimitReachedTakesPrecedenceOverBasePriceRangeButFollowsSyntaxValidation() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        for (int i = 1; i <= 5; i++) {
            createPlayerId(token, auctionId, minimalPlayerBody("Cap" + i, "BATSMAN"));
        }

        // BR-12: syntax validation (400 blank firstName) comes BEFORE 409 PLAYER_LIMIT_REACHED
        Map<String, Object> badSyntax = minimalPlayerBody("", "BATSMAN");
        postPlayer(token, auctionId, badSyntax)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        // BR-12: 409 PLAYER_LIMIT_REACHED comes BEFORE basePrice range 400 (900 is round, below minBid 1,000)
        Map<String, Object> outOfRangePrice = validPlayerWithoutPhone("Sixth", null, "BATSMAN", 900L);
        postPlayer(token, auctionId, outOfRangePrice)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_LIMIT_REACHED"))
                .body("currentPlayers", equalTo(5))
                .body("maxPlayers", equalTo(5));
    }
}
