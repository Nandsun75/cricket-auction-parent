package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.player.PlayerLots;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Developer component tests for FEAT-007 on real PostgreSQL:
 * full live lot flow, maxBid fixed-per-lot & pool edge cases, check orders, per-auction lock concurrency,
 * restart recovery (BR-12), LOT_CLOSING & DB-failure reopen, LOT_HAS_BIDS, AuctionCompleted eviction,
 * FinalLog events, and FEAT-024 chosen put-up.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class LiveLotComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_100_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9876500001L);

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    AuctionDirectory auctionDirectory;

    @Autowired
    LiveAuctionStore store;

    @MockitoSpyBean
    PlayerLots playerLots;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void fullLifecycleMaxBidFixedPerLotLivePlayerAddAndCompletedEviction(CapturedOutput output) throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String auctioneerToken = token(auctioneerId, "AUCTIONEER");
        String publicId = createLiveAuction(
                auctioneerToken, "Lot Lifecycle", 15_000L, 3, 4, 1_000L, 500L, 7, null);
        long internalAuctionId = auctionDirectory.find(publicId).id();

        // While LIVE with no lot open, Complete works? Wait: first test DRAFT state in a separate auction
        String draftPublicId = createReadyAuction(
                auctioneerToken, "Draft State", 15_000L, 3, 4, 1_000L, 500L, 7, null);

        // DRAFT live/state (public, no token) -> lot=null, maxBid=null, canBid=null
        HttpResponse<String> draftRes = send("GET", "/api/v1/auctions/" + draftPublicId + "/live/state",
                null, "req-draft-state");
        assertThat(draftRes.statusCode()).isEqualTo(200);
        JsonNode draftJson = jsonMapper.readTree(draftRes.body());
        assertThat(draftJson.get("auctionStatus").asString()).isEqualTo("DRAFT");
        assertThat(draftJson.get("lot").isNull()).isTrue();
        assertThat(draftJson.get("teams")).hasSize(2);
        assertThat(draftJson.get("teams").get(0).get("maxBid").isNull()).isTrue();
        assertThat(draftJson.get("teams").get(0).get("canBid").isNull()).isTrue();
        assertThat(draftJson.get("counts").get("available").asInt()).isEqualTo(7);
        assertThat(store.get(auctionDirectory.find(draftPublicId).id())).isNull();

        // DRAFT put up and unsold -> 409 AUCTION_NOT_LIVE without state extension
        HttpResponse<String> draftPutUp = send("POST", "/api/v1/auctions/" + draftPublicId + "/lots",
                auctioneerToken, "req-draft-putup");
        assertErrorWithoutState(draftPutUp, 409, "AUCTION_NOT_LIVE");

        HttpResponse<String> draftUnsold = sendJson("POST",
                "/api/v1/auctions/" + draftPublicId + "/lots/current/unsold",
                auctioneerToken, "req-draft-unsold", "{\"lotId\":\"any\",\"version\":0}");
        assertErrorWithoutState(draftUnsold, 409, "AUCTION_NOT_LIVE");

        // LIVE put up ignoring body & text/plain Content-Type -> 201
        HttpResponse<String> putUpRes = sendWithContentType("POST",
                "/api/v1/auctions/" + publicId + "/lots",
                auctioneerToken, "req-putup-1", "text/plain", "ignored body");
        assertThat(putUpRes.statusCode()).as(putUpRes.body()).isEqualTo(201);
        JsonNode opened = jsonMapper.readTree(putUpRes.body());
        assertThat(opened.get("auctionStatus").asString()).isEqualTo("LIVE");
        String lotId = opened.get("lot").get("lotId").asString();
        assertThat(lotId).isNotBlank();
        assertThat(opened.get("lot").get("openingPrice").asLong()).isEqualTo(1_000L);
        assertThat(opened.get("lot").get("currentPrice").isNull()).isTrue();
        assertThat(opened.get("lot").get("leadingTeamId").isNull()).isTrue();
        assertThat(opened.get("lot").get("version").asLong()).isZero();
        assertThat(opened.get("lot").get("state").asString()).isEqualTo("OPEN");
        assertThat(opened.get("lot").get("bids")).isEmpty();
        assertThat(opened.get("lot").get("bidOptions").toString()).isEqualTo("[1000,1500,2500]");
        assertThat(opened.get("lot").get("currentRaise").asLong()).isEqualTo(500L);
        assertThat(opened.get("teams").get(0).get("maxBid").asLong()).isEqualTo(13_000L);
        assertThat(opened.get("teams").get(0).get("canBid").asBoolean()).isTrue();
        assertThat(opened.get("counts").get("available").asInt()).isEqualTo(6);
        assertThat(opened.get("counts").get("inBidding").asInt()).isEqualTo(1);

        // Add a new AVAILABLE player while lot is open -> counts updates on GET /live/state, maxBid stays fixed!
        HttpResponse<String> addPlayerRes = sendJson("POST", "/api/v1/auctions/" + publicId + "/players",
                auctioneerToken, "req-add-live", """
                        {"firstName":"Extra","lastName":"Player","role":"BOWLER","basePrice":1000}
                        """);
        assertThat(addPlayerRes.statusCode()).isEqualTo(201);

        HttpResponse<String> liveStateRes = send("GET", "/api/v1/auctions/" + publicId + "/live/state",
                null, "req-live-state-1");
        assertThat(liveStateRes.statusCode()).isEqualTo(200);
        JsonNode liveState = jsonMapper.readTree(liveStateRes.body());
        assertThat(liveState.get("counts").get("available").asInt()).isEqualTo(7);
        assertThat(liveState.get("teams").get(0).get("maxBid").asLong()).isEqualTo(13_000L);

        // Complete while lot open -> 409 BIDDING_IN_PROGRESS
        HttpResponse<String> completeBlocked = send("POST", "/api/v1/auctions/" + publicId + "/complete",
                auctioneerToken, "req-complete-blocked");
        assertThat(completeBlocked.statusCode()).isEqualTo(409);
        assertThat(completeBlocked.body()).contains("BIDDING_IN_PROGRESS");

        // Unsold with wrong version -> 409 BID_OUTDATED carrying state
        HttpResponse<String> wrongVer = sendJson("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                auctioneerToken, "req-unsold-bad-ver",
                "{\"lotId\":\"" + lotId + "\",\"version\":5}");
        assertErrorWithState(wrongVer, 409, "BID_OUTDATED");

        // Unsold succeeds -> 200 with lot = null, counts.unsold = 1
        HttpResponse<String> unsoldRes = sendJson("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                auctioneerToken, "req-unsold-1",
                "{\"lotId\":\"" + lotId + "\",\"version\":0}");
        assertThat(unsoldRes.statusCode()).as(unsoldRes.body()).isEqualTo(200);
        JsonNode afterUnsold = jsonMapper.readTree(unsoldRes.body());
        assertThat(afterUnsold.get("lot").isNull()).isTrue();
        assertThat(afterUnsold.get("counts").get("unsold").asInt()).isEqualTo(1);
        assertThat(afterUnsold.get("teams").get(0).get("maxBid").isNull()).isTrue();
        assertThat(afterUnsold.get("teams").get(0).get("canBid").isNull()).isTrue();

        // Second unsold with same lotId -> 409 NO_OPEN_LOT with state
        HttpResponse<String> secondUnsold = sendJson("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                auctioneerToken, "req-unsold-2",
                "{\"lotId\":\"" + lotId + "\",\"version\":0}");
        assertErrorWithState(secondUnsold, 409, "NO_OPEN_LOT");

        // Complete succeeds and AuctionCompleted evicts memory
        assertThat(store.get(internalAuctionId)).isNotNull();
        HttpResponse<String> completeOk = send("POST", "/api/v1/auctions/" + publicId + "/complete",
                auctioneerToken, "req-complete-ok");
        assertThat(completeOk.statusCode()).isEqualTo(200);
        assertThat(store.get(internalAuctionId)).isNull();

        // COMPLETED GET /live/state built from DB without caching in memory
        HttpResponse<String> completedStateRes = send("GET", "/api/v1/auctions/" + publicId + "/live/state",
                null, "req-completed-state");
        assertThat(completedStateRes.statusCode()).isEqualTo(200);
        JsonNode completedState = jsonMapper.readTree(completedStateRes.body());
        assertThat(completedState.get("auctionStatus").asString()).isEqualTo("COMPLETED");
        assertThat(completedState.get("lot").isNull()).isTrue();
        assertThat(store.get(internalAuctionId)).isNull();

        // FinalLog recorded lot.opened and lot.unsold
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"final_log\""))
                .toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-putup-1") && l.contains("lot.opened"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-unsold-1") && l.contains("lot.unsold"));
    }

    @Test
    void maxBidExcludesUnsoldAndHandlesShortPoolAndNoTeamCanBid() throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");

        // AC-4: budget 15000, minBid 1000, min 3, max 4, 7 players at basePrice 3000.
        // Mark 5 unsold, put up 6th -> pool has 1 player at 3000, missing 1 at minBid 1000 -> reserve 4000 -> maxBid 11000
        String publicId = createLiveAuction(token, "Pool Short", 15_000L, 3, 4, 1_000L, 500L, 7, 3_000L);
        for (int i = 0; i < 5; i++) {
            HttpResponse<String> up = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-up-" + i);
            assertThat(up.statusCode()).isEqualTo(201);
            String lotId = jsonMapper.readTree(up.body()).get("lot").get("lotId").asString();
            HttpResponse<String> un = sendJson("POST", "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                    token, "req-un-" + i, "{\"lotId\":\"" + lotId + "\",\"version\":0}");
            assertThat(un.statusCode()).isEqualTo(200);
        }

        HttpResponse<String> sixth = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-up-6");
        assertThat(sixth.statusCode()).isEqualTo(201);
        JsonNode sixthJson = jsonMapper.readTree(sixth.body());
        assertThat(sixthJson.get("teams").get(0).get("maxBid").asLong()).isEqualTo(11_000L);
        assertThat(sixthJson.get("teams").get(0).get("canBid").asBoolean()).isTrue();
        assertThat(sixthJson.get("counts").get("available").asInt()).isEqualTo(1);
        assertThat(sixthJson.get("counts").get("unsold").asInt()).isEqualTo(5);

        // Unsold 6th and 7th -> then 8th put up returns 409 NO_PLAYER_AVAILABLE with state
        for (int i = 5; i < 7; i++) {
            String lotId;
            if (i == 5) {
                lotId = sixthJson.get("lot").get("lotId").asString();
            } else {
                HttpResponse<String> up = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-up-7");
                assertThat(up.statusCode()).isEqualTo(201);
                lotId = jsonMapper.readTree(up.body()).get("lot").get("lotId").asString();
            }
            HttpResponse<String> un = sendJson("POST", "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                    token, "req-un-" + i, "{\"lotId\":\"" + lotId + "\",\"version\":0}");
            assertThat(un.statusCode()).isEqualTo(200);
        }

        HttpResponse<String> exhausted = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-up-empty");
        assertErrorWithState(exhausted, 409, "NO_PLAYER_AVAILABLE");
        assertThat(jsonMapper.readTree(exhausted.body()).get("state").get("counts").get("unsold").asInt())
                .isEqualTo(7);

        // AC-3 part 2: budget 12000, minBid 500, basePrice 5000 -> maxBid = 2000, canBid = false, put up still allowed
        String lowBudgetToken = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String lowBudgetId = createLiveAuction(lowBudgetToken, "Low Budget", 12_000L, 3, 4, 500L, 500L, 7, 5_000L);
        HttpResponse<String> lowRes = send("POST", "/api/v1/auctions/" + lowBudgetId + "/lots",
                lowBudgetToken, "req-low-up");
        assertThat(lowRes.statusCode()).isEqualTo(201);
        JsonNode lowJson = jsonMapper.readTree(lowRes.body());
        assertThat(lowJson.get("teams").get(0).get("maxBid").asLong()).isEqualTo(2_000L);
        assertThat(lowJson.get("teams").get(0).get("canBid").asBoolean()).isFalse();
    }

    @Test
    void restartRecoveryReopensInBiddingLotAcrossAllThreeEntryPoints(CapturedOutput output) throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");
        String publicId = createLiveAuction(token, "Restart Test", 15_000L, 3, 4, 1_000L, 500L, 7, null);

        HttpResponse<String> putUpRes = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-pre-up");
        assertThat(putUpRes.statusCode()).isEqualTo(201);
        JsonNode preLot = jsonMapper.readTree(putUpRes.body()).get("lot");
        String preLotId = preLot.get("lotId").asString();
        long prePlayerId = preLot.get("player").get("id").asLong();

        // 1. Simulate restart -> POST /lots recovers IN_BIDDING and returns 409 LOT_ALREADY_OPEN with state
        store.clearForTest();
        HttpResponse<String> postLotsAfterRestart = send("POST", "/api/v1/auctions/" + publicId + "/lots",
                token, "req-restart-lots");
        assertErrorWithState(postLotsAfterRestart, 409, "LOT_ALREADY_OPEN");
        JsonNode recovered1 = jsonMapper.readTree(postLotsAfterRestart.body()).get("state").get("lot");
        assertThat(recovered1.get("player").get("id").asLong()).isEqualTo(prePlayerId);
        assertThat(recovered1.get("lotId").asString()).isNotEqualTo(preLotId);
        assertThat(recovered1.get("bids")).isEmpty();
        assertThat(recovered1.get("version").asLong()).isZero();

        // 2. Simulate restart -> POST /unsold with pre-restart lotId returns 409 NO_OPEN_LOT with restarted state
        store.clearForTest();
        HttpResponse<String> unsoldAfterRestart = sendJson("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                token, "req-restart-unsold",
                "{\"lotId\":\"" + preLotId + "\",\"version\":0}");
        assertErrorWithState(unsoldAfterRestart, 409, "NO_OPEN_LOT");
        JsonNode recovered2 = jsonMapper.readTree(unsoldAfterRestart.body()).get("state").get("lot");
        assertThat(recovered2.get("player").get("id").asLong()).isEqualTo(prePlayerId);
        assertThat(recovered2.get("lotId").asString()).isNotEqualTo(preLotId);

        // 3. Simulate restart -> GET /live/state recovers and returns 200 with restarted lot
        store.clearForTest();
        HttpResponse<String> stateAfterRestart = send("GET", "/api/v1/auctions/" + publicId + "/live/state",
                null, "req-restart-state");
        assertThat(stateAfterRestart.statusCode()).isEqualTo(200);
        JsonNode stateJson = jsonMapper.readTree(stateAfterRestart.body());
        String recoveredLotId = stateJson.get("lot").get("lotId").asString();
        assertThat(stateJson.get("lot").get("player").get("id").asLong()).isEqualTo(prePlayerId);
        assertThat(recoveredLotId).isNotEqualTo(preLotId);
        assertThat(stateJson.get("teams").get(0).get("maxBid").asLong()).isEqualTo(13_000L);

        // Recovered lotId can then be marked unsold -> 200
        HttpResponse<String> cleanUnsold = sendJson("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                token, "req-post-restart-unsold",
                "{\"lotId\":\"" + recoveredLotId + "\",\"version\":0}");
        assertThat(cleanUnsold.statusCode()).isEqualTo(200);

        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"final_log\""))
                .toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-restart-lots") && l.contains("lot.restarted"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-restart-unsold") && l.contains("lot.restarted"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-restart-state") && l.contains("lot.restarted"));
    }

    @Test
    void concurrentPutUpSerializedByPerAuctionLockOnlyOneSucceeds() throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");
        String publicId = createLiveAuction(token, "Lock Race", 15_000L, 3, 4, 1_000L, 500L, 7, null);

        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final int idx = i;
            calls.add(() -> send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-race-" + idx));
        }
        List<HttpResponse<String>> results = race(calls);

        long created = results.stream().filter(r -> r.statusCode() == 201).count();
        long conflicts = results.stream()
                .filter(r -> r.statusCode() == 409 && r.body().contains("LOT_ALREADY_OPEN"))
                .count();
        assertThat(created).isEqualTo(1L);
        assertThat(conflicts).isEqualTo(7L);
    }

    @Test
    void lotClosingReturnedWhileDbWriteInFlightAndReopensToOpenOnDbFailure() throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");
        String publicId = createLiveAuction(token, "Closing & Reopen", 15_000L, 3, 4, 1_000L, 500L, 7, null);

        HttpResponse<String> putUpRes = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-close-up");
        assertThat(putUpRes.statusCode()).isEqualTo(201);
        String lotId = jsonMapper.readTree(putUpRes.body()).get("lot").get("lotId").asString();
        String body = "{\"lotId\":\"" + lotId + "\",\"version\":0}";

        // 1. Simulate DB failure in markUnsold -> lot must reopen from CLOSING back to OPEN
        try {
            doThrow(new RuntimeException("simulated db error"))
                    .when(playerLots).markUnsold(anyLong(), anyLong());
            HttpResponse<String> failed = sendJson("POST",
                    "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                    token, "req-unsold-dbfail", body);
            assertThat(failed.statusCode()).isEqualTo(500);
        } finally {
            doCallRealMethod().when(playerLots).markUnsold(anyLong(), anyLong());
        }

        // Verify reopened to OPEN via GET /live/state
        HttpResponse<String> afterFailState = send("GET", "/api/v1/auctions/" + publicId + "/live/state",
                null, "req-after-dbfail");
        assertThat(afterFailState.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(afterFailState.body()).get("lot").get("state").asString())
                .isEqualTo("OPEN");

        // 2. Pause markUnsold in flight -> concurrent unsold receives 409 LOT_CLOSING with state.lot.state=CLOSING
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            doAnswer(inv -> {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("release timed out");
                }
                return inv.callRealMethod();
            }).when(playerLots).markUnsold(anyLong(), anyLong());

            Future<HttpResponse<String>> firstUnsold = pool.submit(() -> sendJson("POST",
                    "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                    token, "req-unsold-inflight", body));

            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

            HttpResponse<String> concurrentUnsold = sendJson("POST",
                    "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                    token, "req-unsold-closing", body);
            assertErrorWithState(concurrentUnsold, 409, "LOT_CLOSING");
            assertThat(jsonMapper.readTree(concurrentUnsold.body())
                    .get("state").get("lot").get("state").asString()).isEqualTo("CLOSING");

            release.countDown();
            HttpResponse<String> finished = firstUnsold.get(10, TimeUnit.SECONDS);
            assertThat(finished.statusCode()).isEqualTo(200);
            assertThat(jsonMapper.readTree(finished.body()).get("lot").isNull()).isTrue();
        } finally {
            release.countDown();
            doCallRealMethod().when(playerLots).markUnsold(anyLong(), anyLong());
            pool.shutdownNow();
        }
    }

    @Test
    void lotHasBidsAndAuthAndTokenValidationChecks() throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        long otherAuctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");
        String otherToken = token(otherAuctioneerId, "AUCTIONEER");
        String viewerToken = token(USER_SEQ.getAndIncrement(), "TEAM_OWNER");

        String publicId = createLiveAuction(token, "Auth & Bids", 15_000L, 3, 4, 1_000L, 500L, 7, null);
        long internalId = auctionDirectory.find(publicId).id();

        // Bad token on public GET /live/state -> 401 UNAUTHENTICATED
        HttpResponse<String> badJwtState = send("GET", "/api/v1/auctions/" + publicId + "/live/state",
                "invalid.jwt.token", "req-bad-jwt");
        assertThat(badJwtState.statusCode()).isEqualTo(401);
        assertThat(badJwtState.body()).contains("UNAUTHENTICATED");

        // Unknown auction -> 404 AUCTION_NOT_FOUND
        HttpResponse<String> unknownState = send("GET", "/api/v1/auctions/ZZZZZZZZZZZZ/live/state",
                null, "req-unknown-state");
        assertThat(unknownState.statusCode()).isEqualTo(404);
        assertThat(unknownState.body()).contains("AUCTION_NOT_FOUND");

        // Non-AUCTIONEER -> 403 FORBIDDEN before 415
        HttpResponse<String> forbidden = sendWithContentType("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                viewerToken, "req-forbidden", "text/plain", "hi");
        assertThat(forbidden.statusCode()).isEqualTo(403);
        assertThat(forbidden.body()).contains("FORBIDDEN");

        // Other auctioneer -> 403 NOT_AUCTION_OWNER
        HttpResponse<String> notOwner = send("POST", "/api/v1/auctions/" + publicId + "/lots",
                otherToken, "req-not-owner");
        assertThat(notOwner.statusCode()).isEqualTo(403);
        assertThat(notOwner.body()).contains("NOT_AUCTION_OWNER");

        // Put up then simulate an in-memory bid -> 409 LOT_HAS_BIDS with state
        HttpResponse<String> up = send("POST", "/api/v1/auctions/" + publicId + "/lots", token, "req-bids-up");
        assertThat(up.statusCode()).isEqualTo(201);
        JsonNode upJson = jsonMapper.readTree(up.body());
        String lotId = upJson.get("lot").get("lotId").asString();
        long teamId = upJson.get("teams").get(0).get("teamId").asLong();

        var lock = store.lockFor(internalId);
        lock.lock();
        try {
            store.get(internalId).lot().recordBid(teamId, 1_000L, Instant.parse("2026-12-20T13:45:12Z"));
        } finally {
            lock.unlock();
        }

        HttpResponse<String> hasBids = sendJson("POST",
                "/api/v1/auctions/" + publicId + "/lots/current/unsold",
                token, "req-has-bids", "{\"lotId\":\"" + lotId + "\",\"version\":0}");
        assertErrorWithState(hasBids, 409, "LOT_HAS_BIDS");
        JsonNode hasBidsState = jsonMapper.readTree(hasBids.body()).get("state");
        assertThat(hasBidsState.get("lot").get("bids")).hasSize(1);
        assertThat(hasBidsState.get("lot").get("bids").get(0).get("seq").asLong()).isEqualTo(1L);
        assertThat(hasBidsState.get("lot").get("bids").get(0).get("teamId").asLong()).isEqualTo(teamId);
        assertThat(hasBidsState.get("lot").get("bids").get(0).get("amount").asLong()).isEqualTo(1_000L);
    }

    @Test
    void putsUpTheChosenPlayerWithGuardedChecksAndLogsThePick(CapturedOutput output) throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");
        String publicId = createLiveAuction(token, "Chosen Pick", 15_000L, 3, 4, 1_000L, 500L, 7, null);
        long auctionId = auctionDirectory.find(publicId).id();
        List<Long> ids = playerIds(auctionId);
        String otherPublicId = createReadyAuction(token, "Other Pool", 15_000L, 3, 4, 1_000L, 500L, 1, null);
        long foreignPlayer = playerIds(auctionDirectory.find(otherPublicId).id()).getFirst();
        String lots = "/api/v1/auctions/" + publicId + "/lots";

        // FEAT-024 AC-4: a player of another auction -> 404 PLAYER_NOT_FOUND, nothing opened
        assertErrorWithoutState(sendJson("POST", lots, token, "req-chosen-foreign",
                "{\"playerId\":" + foreignPlayer + "}"), 404, "PLAYER_NOT_FOUND");
        assertThat(statusOf(foreignPlayer)).isEqualTo("AVAILABLE");

        // AC-1: chosen AVAILABLE player is put up -> 201, open lot is that player, IN_BIDDING in the database
        HttpResponse<String> chosenRes = sendJson("POST", lots, token, "req-chosen-1",
                "{\"playerId\":" + ids.get(2) + "}");
        assertThat(chosenRes.statusCode()).as(chosenRes.body()).isEqualTo(201);
        JsonNode opened = jsonMapper.readTree(chosenRes.body());
        assertThat(opened.get("lot").get("player").get("id").asLong()).isEqualTo(ids.get(2));
        assertThat(opened.get("counts").get("inBidding").asInt()).isEqualTo(1);
        assertThat(statusOf(ids.get(2))).isEqualTo("IN_BIDDING");

        // AC-5: a lot is open -> 409 LOT_ALREADY_OPEN with state, the other chosen player stays AVAILABLE
        assertErrorWithState(sendJson("POST", lots, token, "req-chosen-open",
                "{\"playerId\":" + ids.get(0) + "}"), 409, "LOT_ALREADY_OPEN");
        assertThat(statusOf(ids.get(0))).isEqualTo("AVAILABLE");

        // AC-3: IN_BIDDING (re-checked after unsold), UNSOLD and SOLD -> 409 PLAYER_NOT_AVAILABLE with state
        String lotId = opened.get("lot").get("lotId").asString();
        HttpResponse<String> unsold = sendJson("POST", lots + "/current/unsold", token, "req-chosen-unsold",
                "{\"lotId\":\"" + lotId + "\",\"version\":0}");
        assertThat(unsold.statusCode()).as(unsold.body()).isEqualTo(200);
        HttpResponse<String> unsoldPick = sendJson("POST", lots, token, "req-chosen-unsold-pick",
                "{\"playerId\":" + ids.get(2) + "}");
        assertErrorWithState(unsoldPick, 409, "PLAYER_NOT_AVAILABLE");
        JsonNode unsoldState = jsonMapper.readTree(unsoldPick.body()).get("state");
        assertThat(unsoldState.get("lot").isNull()).isTrue();
        assertThat(unsoldState.get("counts").get("unsold").asInt()).isEqualTo(1);

        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = 1000, "
                        + "sold_team_id = (SELECT min(id) FROM team_team WHERE auction_id = :a), sold_at = now() "
                        + "WHERE id = :id")
                .param("a", auctionId)
                .param("id", ids.get(3))
                .update();
        assertErrorWithState(sendJson("POST", lots, token, "req-chosen-sold",
                "{\"playerId\":" + ids.get(3) + "}"), 409, "PLAYER_NOT_AVAILABLE");

        // AC-2: no body -> random AVAILABLE pick as before
        HttpResponse<String> randomRes = send("POST", lots, token, "req-chosen-random");
        assertThat(randomRes.statusCode()).as(randomRes.body()).isEqualTo(201);
        long randomId = jsonMapper.readTree(randomRes.body()).get("lot").get("player").get("id").asLong();
        assertThat(randomId).isNotIn(ids.get(2), ids.get(3)).isIn(ids);

        // BR-5: final_log lot.opened records the pick
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"final_log\""))
                .toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-chosen-1") && l.contains("lot.opened")
                && l.contains("pick=CHOSEN"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-chosen-random") && l.contains("lot.opened")
                && l.contains("pick=RANDOM"));
    }

    @Test
    void concurrentChosenPutUpsOpenExactlyOneLot() throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String token = token(auctioneerId, "AUCTIONEER");
        String publicId = createLiveAuction(token, "Chosen Race", 15_000L, 3, 4, 1_000L, 500L, 7, null);
        List<Long> ids = playerIds(auctionDirectory.find(publicId).id());

        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final long playerId = ids.get(i % 2);
            final int idx = i;
            calls.add(() -> sendJson("POST", "/api/v1/auctions/" + publicId + "/lots", token,
                    "req-chosen-race-" + idx, "{\"playerId\":" + playerId + "}"));
        }
        List<HttpResponse<String>> results = race(calls);

        assertThat(results.stream().filter(r -> r.statusCode() == 201).count()).isEqualTo(1L);
        assertThat(results.stream()
                .filter(r -> r.statusCode() == 409 && r.body().contains("LOT_ALREADY_OPEN"))
                .count()).isEqualTo(7L);
        assertThat(ids.stream().filter(id -> "IN_BIDDING".equals(statusOf(id))).count()).isEqualTo(1L);
    }

    private List<Long> playerIds(long auctionId) {
        return jdbc.sql("SELECT id FROM player_player WHERE auction_id = :a ORDER BY id")
                .param("a", auctionId)
                .query(Long.class)
                .list();
    }

    private String statusOf(long playerId) {
        return jdbc.sql("SELECT status FROM player_player WHERE id = :id")
                .param("id", playerId)
                .query(String.class)
                .single();
    }

    private String createLiveAuction(
            String token,
            String name,
            long budget,
            int minPlayers,
            int maxPlayers,
            long minBid,
            long bidIncrement,
            int playerCount,
            Long basePrice) throws Exception {
        String publicId = createReadyAuction(
                token, name, budget, minPlayers, maxPlayers, minBid, bidIncrement, playerCount, basePrice);
        HttpResponse<String> start = send("POST", "/api/v1/auctions/" + publicId + "/start", token, "req-start");
        assertThat(start.statusCode()).as(start.body()).isEqualTo(200);
        return publicId;
    }

    private String createReadyAuction(
            String token,
            String name,
            long budget,
            int minPlayers,
            int maxPlayers,
            long minBid,
            long bidIncrement,
            int playerCount,
            Long basePrice) throws Exception {
        Instant startAt = Instant.now().plusSeconds(3_600);
        HttpResponse<String> created = sendJson("POST", "/api/v1/auctions", token, "req-create", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": %d,
                  "minPlayersPerTeam": %d,
                  "maxPlayersPerTeam": %d,
                  "minBid": %d,
                  "bidIncrement": %d
                }
                """.formatted(name, startAt, budget, minPlayers, maxPlayers, minBid, bidIncrement));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String publicId = jsonMapper.readTree(created.body()).get("id").asString();
        long auctionId = auctionDirectory.find(publicId).id();

        insertAcceptedTeam(auctionId, "Hyderabad Hawks", registeredUser());
        insertAcceptedTeam(auctionId, "Mumbai Kings", registeredUser());
        insertPlayers(auctionId, playerCount, basePrice);
        return publicId;
    }

    private void insertAcceptedTeam(long auctionId, String name, long ownerUserId) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                        + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                .param("a", auctionId)
                .param("name", name)
                .param("owner", ownerUserId)
                .param("now", now)
                .update();
    }

    private void insertPlayers(long auctionId, int count, Long basePrice) {
        Timestamp now = Timestamp.from(Instant.now());
        for (int i = 1; i <= count; i++) {
            jdbc.sql("INSERT INTO player_player(auction_id, first_name, last_name, role, base_price, created_at, updated_at) "
                            + "VALUES (:a, :fn, :ln, 'BATSMAN', :bp, :now, :now)")
                    .param("a", auctionId)
                    .param("fn", "Player" + i)
                    .param("ln", "Test")
                    .param("bp", basePrice)
                    .param("now", now)
                    .update();
        }
    }

    private long registeredUser() {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "VALUES (:phone, 'Owner', 'User', :now, :now)")
                .param("phone", "+91" + PHONE_SEQ.getAndIncrement())
                .param("now", Timestamp.from(Instant.now()))
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    private void assertErrorWithState(HttpResponse<String> res, int status, String errorCode) throws Exception {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(status);
        JsonNode node = jsonMapper.readTree(res.body());
        assertThat(node.get("errorCode").asString()).isEqualTo(errorCode);
        assertThat(node.has("state")).isTrue();
        assertThat(node.get("state").isObject()).isTrue();
    }

    private void assertErrorWithoutState(HttpResponse<String> res, int status, String errorCode) throws Exception {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(status);
        JsonNode node = jsonMapper.readTree(res.body());
        assertThat(node.get("errorCode").asString()).isEqualTo(errorCode);
        assertThat(node.has("state")).isFalse();
    }

    private List<HttpResponse<String>> race(List<Callable<HttpResponse<String>>> calls) throws Exception {
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (Callable<HttpResponse<String>> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!go.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("go latch timed out");
                    }
                    return call.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<HttpResponse<String>> out = new ArrayList<>();
            for (Future<HttpResponse<String>> future : futures) {
                out.add(future.get(30, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private HttpResponse<String> send(String method, String path, String token, String requestId) throws Exception {
        return sendWithContentType(method, path, token, requestId, null, null);
    }

    private HttpResponse<String> sendJson(String method, String path, String token, String requestId, String json)
            throws Exception {
        return sendWithContentType(method, path, token, requestId, "application/json", json);
    }

    private HttpResponse<String> sendWithContentType(
            String method, String path, String token, String requestId, String contentType, String body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        if (body != null) {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String token(long userId, String role) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("roles", List.of(role))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
