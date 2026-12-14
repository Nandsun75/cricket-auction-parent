package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-004 AC-19: default 1,000-player cap per auction — 1001st add returns 409 PLAYER_LIMIT_REACHED
 * with currentPlayers/maxPlayers, editing at cap succeeds, and deleting one player frees a slot.
 */
@Tag("FEAT-004")
class FEAT004PlayerCapFT extends FunctionalTestBase {

    @Test
    @Tag("AC-19")
    void default1000PlayerCapBlocks1001stAllowsEditAndFreesSlotOnDelete() throws Exception {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        // Populate 1,000 players using a small worker pool reusing A's single token
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Long> createdIds = new ArrayList<>(1_000);
        try {
            List<Callable<Response>> tasks = new ArrayList<>(1_000);
            for (int i = 0; i < 1_000; i++) {
                final int idx = i;
                tasks.add(() -> postPlayer(token, auctionId, minimalPlayerBody("Player" + idx, "BATSMAN")));
            }
            List<Future<Response>> futures = pool.invokeAll(tasks);
            for (Future<Response> future : futures) {
                Response resp = future.get();
                resp.then().statusCode(201);
                createdIds.add(((Number) resp.path("id")).longValue());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(createdIds).hasSize(1_000);

        // 1001st add -> 409 PLAYER_LIMIT_REACHED with currentPlayers = 1000, maxPlayers = 1000
        postPlayer(token, auctionId, minimalPlayerBody("Player1001", "BATSMAN"))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_LIMIT_REACHED"))
                .body("currentPlayers", equalTo(1_000))
                .body("maxPlayers", equalTo(1_000))
                .body("requestId", notNullValue());

        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(1_000));

        // Editing one of the 1,000 players -> 200
        long targetId = createdIds.get(0);
        Map<String, Object> edit = editPlayerBody(minimalPlayerBody("EditedAtCap", "BOWLER"), 0);
        putPlayer(token, auctionId, targetId, edit)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("EditedAtCap"))
                .body("version", equalTo(1));

        // Deleting one player frees a place -> adding a player succeeds (201) and total stays 1,000
        deletePlayer(token, auctionId, targetId).then().statusCode(204);
        postPlayer(token, auctionId, minimalPlayerBody("Replacement", "ALL_ROUNDER"))
                .then()
                .statusCode(201);
        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(1_000));
    }
}
