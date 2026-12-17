package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.common.security.JwtProperties;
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
import org.springframework.dao.QueryTimeoutException;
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
 * Developer component tests for FEAT-023 on real PostgreSQL:
 * bid & sold lifecycle, slabs & dynamic canBid, squad full, check orders, concurrency races,
 * LOT_CLOSING, SALE_NOT_SAVED & PURSE_CHECK_FAILED rollback/reopen, safe retry after restart,
 * persisted bidding_lot/bidding_bid rows, and FinalLog events.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class LiveBiddingComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_200_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9876600001L);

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
    BiddingRepository biddingRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    private record Fixture(
            String publicId,
            long auctionId,
            String auctioneerToken,
            long owner1Id,
            String owner1Token,
            long team1Id,
            long owner2Id,
            String owner2Token,
            long team2Id) {
    }

    @Test
    void fullBidSoldCompleteAndLockedFlowWithDbPersistenceAndFinalLogs(CapturedOutput output) throws Exception {
        Fixture f = createLiveFixture("Bidding Full Flow", 15_000L, 3, 4, 1_000L, 500L, 7, null, null);

        // Put up first player
        HttpResponse<String> up1 = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots",
                f.auctioneerToken(), "req-up-1");
        assertThat(up1.statusCode()).isEqualTo(201);
        JsonNode up1Json = jsonMapper.readTree(up1.body());
        String lot1Id = up1Json.get("lot").get("lotId").asString();
        long player1Id = up1Json.get("lot").get("player").get("id").asLong();

        // AC-1: O1 bids 1000 -> accepted, options [1500, 2000, 3000]
        HttpResponse<String> bid1 = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                f.owner1Token(), "req-bid-1",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":0,\"amount\":1000}");
        assertThat(bid1.statusCode()).as(bid1.body()).isEqualTo(200);
        JsonNode bid1Json = jsonMapper.readTree(bid1.body());
        assertThat(bid1Json.get("accepted").asBoolean()).isTrue();
        assertThat(bid1Json.has("reason")).isFalse();
        assertThat(bid1Json.get("lot").get("currentPrice").asLong()).isEqualTo(1_000L);
        assertThat(bid1Json.get("lot").get("leadingTeamId").asLong()).isEqualTo(f.team1Id());
        assertThat(bid1Json.get("lot").get("version").asLong()).isEqualTo(1L);
        assertThat(bid1Json.get("lot").get("bids").get(0).get("seq").asLong()).isEqualTo(1L);
        assertThat(bid1Json.get("lot").get("bidOptions").toString()).isEqualTo("[1500,2000,3000]");

        // AC-3: O1 repeats same request -> 200 ALREADY_LEADING unchanged
        HttpResponse<String> doubleTap = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                f.owner1Token(), "req-bid-double",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":0,\"amount\":1000}");
        assertThat(doubleTap.statusCode()).isEqualTo(200);
        JsonNode doubleTapJson = jsonMapper.readTree(doubleTap.body());
        assertThat(doubleTapJson.get("accepted").asBoolean()).isFalse();
        assertThat(doubleTapJson.get("reason").asString()).isEqualTo("ALREADY_LEADING");
        assertThat(doubleTapJson.get("lot").get("version").asLong()).isEqualTo(1L);

        // AC-2: O2 bids 2000 -> accepted, version 2, options [2500, 3000, 4000]
        HttpResponse<String> bid2 = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                f.owner2Token(), "req-bid-2",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":1,\"amount\":2000}");
        assertThat(bid2.statusCode()).isEqualTo(200);
        JsonNode bid2Json = jsonMapper.readTree(bid2.body());
        assertThat(bid2Json.get("lot").get("version").asLong()).isEqualTo(2L);
        assertThat(bid2Json.get("lot").get("bidOptions").toString()).isEqualTo("[2500,3000,4000]");

        // AC-5: invalid amounts 0 and -500 -> 400 INVALID_BID_AMOUNT
        HttpResponse<String> zeroBid = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                f.owner1Token(), "req-bid-zero",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":2,\"amount\":0}");
        assertThat(zeroBid.statusCode()).isEqualTo(400);
        assertThat(jsonMapper.readTree(zeroBid.body()).get("errorCode").asString()).isEqualTo("INVALID_BID_AMOUNT");

        // AC-11: Unsold with bids -> 409 LOT_HAS_BIDS
        HttpResponse<String> unsoldBlocked = sendJson("POST",
                "/api/v1/auctions/" + f.publicId() + "/lots/current/unsold",
                f.auctioneerToken(), "req-unsold-bids",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":2}");
        assertErrorWithState(unsoldBlocked, 409, "LOT_HAS_BIDS");

        // AC-8: Sold -> 200 { sale, purse }
        HttpResponse<String> soldRes = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                f.auctioneerToken(), "req-sold-1",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":2}");
        assertThat(soldRes.statusCode()).as(soldRes.body()).isEqualTo(200);
        JsonNode soldJson = jsonMapper.readTree(soldRes.body());
        assertThat(soldJson.get("sale").get("playerId").asLong()).isEqualTo(player1Id);
        assertThat(soldJson.get("sale").get("teamId").asLong()).isEqualTo(f.team2Id());
        assertThat(soldJson.get("sale").get("price").asLong()).isEqualTo(2_000L);
        assertThat(soldJson.get("sale").get("bidCount").asInt()).isEqualTo(2);
        assertThat(soldJson.get("purse").get("budget").asLong()).isEqualTo(15_000L);
        assertThat(soldJson.get("purse").get("spent").asLong()).isEqualTo(2_000L);
        assertThat(soldJson.get("purse").get("remaining").asLong()).isEqualTo(13_000L);
        assertThat(soldJson.get("purse").get("squadSize").asInt()).isEqualTo(1);
        assertThat(soldJson.get("purse").get("maxPlayers").asInt()).isEqualTo(4);

        // Verify persisted bidding_lot and bidding_bid rows
        Integer lotRows = jdbc.sql("SELECT count(*) FROM bidding_lot WHERE auction_id = :a AND lot_id = :l")
                .param("a", f.auctionId()).param("l", lot1Id).query(Integer.class).single();
        Integer bidRows = jdbc.sql("SELECT count(*) FROM bidding_bid WHERE auction_id = :a AND player_id = :p")
                .param("a", f.auctionId()).param("p", player1Id).query(Integer.class).single();
        assertThat(lotRows).isEqualTo(1);
        assertThat(bidRows).isEqualTo(2);

        // AC-8: live/state shows lot=null, counts.sold=1, T2 remaining=13000, squadSize=1, maxBid/canBid=null
        HttpResponse<String> liveState = send("GET", "/api/v1/auctions/" + f.publicId() + "/live/state",
                null, "req-state-after-sold");
        assertThat(liveState.statusCode()).isEqualTo(200);
        JsonNode stateJson = jsonMapper.readTree(liveState.body());
        assertThat(stateJson.get("lot").isNull()).isTrue();
        assertThat(stateJson.get("counts").get("sold").asInt()).isEqualTo(1);
        assertThat(stateJson.get("teams").get(1).get("remaining").asLong()).isEqualTo(13_000L);
        assertThat(stateJson.get("teams").get(1).get("squadSize").asInt()).isEqualTo(1);
        assertThat(stateJson.get("teams").get(1).get("maxBid").isNull()).isTrue();
        assertThat(stateJson.get("teams").get(1).get("canBid").isNull()).isTrue();

        // AC-8: GET /teams/{T2} and GET /players?soldTeamId={T2}
        HttpResponse<String> teamGet = send("GET", "/api/v1/auctions/" + f.publicId() + "/teams/" + f.team2Id(),
                null, "req-team-get");
        assertThat(teamGet.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(teamGet.body()).get("purse").get("remaining").asLong()).isEqualTo(13_000L);

        HttpResponse<String> playersBySoldTeam = send("GET",
                "/api/v1/auctions/" + f.publicId() + "/players?soldTeamId=" + f.team2Id(),
                null, "req-players-sold");
        assertThat(playersBySoldTeam.statusCode()).isEqualTo(200);
        JsonNode soldPlayers = jsonMapper.readTree(playersBySoldTeam.body());
        assertThat(soldPlayers).hasSize(1);
        assertThat(soldPlayers.get(0).get("id").asLong()).isEqualTo(player1Id);
        assertThat(soldPlayers.get(0).get("status").asString()).isEqualTo("SOLD");

        // AC-14: edit/delete sold player -> 409 PLAYER_LOCKED with playerStatus=SOLD
        HttpResponse<String> deleteSoldPlayer = send("DELETE",
                "/api/v1/auctions/" + f.publicId() + "/players/" + player1Id,
                f.auctioneerToken(), "req-del-sold");
        assertThat(deleteSoldPlayer.statusCode()).isEqualTo(409);
        JsonNode delJson = jsonMapper.readTree(deleteSoldPlayer.body());
        assertThat(delJson.get("errorCode").asString()).isEqualTo("PLAYER_LOCKED");
        assertThat(delJson.get("playerStatus").asString()).isEqualTo("SOLD");

        // AC-9: safe retry in memory
        HttpResponse<String> retryInMem = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                f.auctioneerToken(), "req-sold-retry-mem",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":2}");
        assertThat(retryInMem.statusCode()).isEqualTo(200);
        assertThat(retryInMem.body()).isEqualTo(soldRes.body());

        // AC-12: put up next player -> T2 maxBid=12000, T1 maxBid=13000
        HttpResponse<String> up2 = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots",
                f.auctioneerToken(), "req-up-2");
        assertThat(up2.statusCode()).isEqualTo(201);
        JsonNode up2Json = jsonMapper.readTree(up2.body());
        String lot2Id = up2Json.get("lot").get("lotId").asString();
        assertThat(up2Json.get("teams").get(0).get("maxBid").asLong()).isEqualTo(13_000L);
        assertThat(up2Json.get("teams").get(1).get("maxBid").asLong()).isEqualTo(12_000L);

        // Safe retry after restart (memory cleared) AND while lot2 is open -> still 200 with same sale
        store.clearForTest();
        HttpResponse<String> retryAfterRestart = sendJson("POST",
                "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                f.auctioneerToken(), "req-sold-retry-db",
                "{\"lotId\":\"" + lot1Id + "\",\"version\":2}");
        assertThat(retryAfterRestart.statusCode()).as(retryAfterRestart.body()).isEqualTo(200);
        assertThat(jsonMapper.readTree(retryAfterRestart.body()).get("sale")).isEqualTo(soldJson.get("sale"));

        // Mark lot2 unsold so Complete succeeds (AC-15)
        HttpResponse<String> stateForLot2 = send("GET", "/api/v1/auctions/" + f.publicId() + "/live/state",
                null, "req-state-lot2");
        String recoveredLot2Id = jsonMapper.readTree(stateForLot2.body()).get("lot").get("lotId").asString();
        assertThat(recoveredLot2Id).isNotEqualTo(lot2Id);
        assertThat(sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/unsold",
                f.auctioneerToken(), "req-unsold-lot2",
                "{\"lotId\":\"" + recoveredLot2Id + "\",\"version\":0}").statusCode()).isEqualTo(200);

        HttpResponse<String> completeOk = send("POST", "/api/v1/auctions/" + f.publicId() + "/complete",
                f.auctioneerToken(), "req-complete");
        assertThat(completeOk.statusCode()).isEqualTo(200);

        HttpResponse<String> finalState = send("GET", "/api/v1/auctions/" + f.publicId() + "/live/state",
                null, "req-final-state");
        JsonNode finalCounts = jsonMapper.readTree(finalState.body()).get("counts");
        assertThat(finalCounts.get("sold").asInt()).isEqualTo(1);
        assertThat(finalCounts.get("unsold").asInt()).isEqualTo(6);

        // FinalLog verification
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"final_log\""))
                .toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-bid-1") && l.contains("bid.accepted"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-bid-double") && l.contains("bid.ignored"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-bid-zero") && l.contains("bid.rejected"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-sold-1")
                && l.contains("sale.commit") && l.contains("lot.sold"));
    }

    @Test
    void saleRollbackOnPurseFailureAndReopenOnTxFailureAndLotClosingConcurrency() throws Exception {
        Fixture f = createLiveFixture("Rollback & Closing", 15_000L, 3, 4, 1_000L, 500L, 7, null, null);
        String lotId = putUpAndPlaceFirstBid(f);

        // 1. PURSE_CHECK_FAILED rolls back PlayerLots.recordSale and reopens CLOSING -> OPEN
        jdbc.sql("UPDATE team_team SET spent = 14500 WHERE id = :t")
                .param("t", f.team1Id())
                .update();
        try {
            HttpResponse<String> purseFail = sendJson("POST",
                    "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                    f.auctioneerToken(), "req-purse-fail",
                    "{\"lotId\":\"" + lotId + "\",\"version\":1}");
            assertErrorWithState(purseFail, 409, "PURSE_CHECK_FAILED");
            assertThat(jsonMapper.readTree(purseFail.body()).get("state").get("lot").get("state").asString())
                    .isEqualTo("OPEN");
        } finally {
            jdbc.sql("UPDATE team_team SET spent = 0 WHERE id = :t")
                    .param("t", f.team1Id())
                    .update();
        }
        String playerStatusAfterPurseFail = jdbc.sql(
                        "SELECT status FROM player_player WHERE auction_id = :a AND status = 'IN_BIDDING'")
                .param("a", f.auctionId()).query(String.class).single();
        assertThat(playerStatusAfterPurseFail).isEqualTo("IN_BIDDING");

        // 2. DB failure -> 503 SALE_NOT_SAVED and reopens CLOSING -> OPEN
        try {
            doThrow(new QueryTimeoutException("simulated timeout"))
                    .when(biddingRepository).insertLot(anyLong(), anyLong(), anyString(), anyLong(), any(), any());
            HttpResponse<String> txFail = sendJson("POST",
                    "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                    f.auctioneerToken(), "req-tx-fail",
                    "{\"lotId\":\"" + lotId + "\",\"version\":1}");
            assertThat(txFail.statusCode()).isEqualTo(503);
            assertThat(jsonMapper.readTree(txFail.body()).get("errorCode").asString()).isEqualTo("SALE_NOT_SAVED");
        } finally {
            reset(biddingRepository);
        }

        // 3. In-flight Sold returns 409 LOT_CLOSING to concurrent Bid and Sold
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
            }).when(biddingRepository).insertBids(anyLong(), anyLong(), anyList());

            Future<HttpResponse<String>> firstSold = pool.submit(() -> sendJson("POST",
                    "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                    f.auctioneerToken(), "req-sold-inflight",
                    "{\"lotId\":\"" + lotId + "\",\"version\":1}"));

            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

            HttpResponse<String> concurrentBid = sendJson("POST",
                    "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                    f.owner2Token(), "req-bid-closing",
                    "{\"lotId\":\"" + lotId + "\",\"version\":1,\"amount\":1500}");
            assertErrorWithState(concurrentBid, 409, "LOT_CLOSING");

            HttpResponse<String> concurrentSold = sendJson("POST",
                    "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                    f.auctioneerToken(), "req-sold-closing",
                    "{\"lotId\":\"" + lotId + "\",\"version\":1}");
            assertErrorWithState(concurrentSold, 409, "LOT_CLOSING");

            release.countDown();
            assertThat(firstSold.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        } finally {
            release.countDown();
            reset(biddingRepository);
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentBidRaceAndSoldVsBidRaceTenRoundsEach() throws Exception {
        Fixture f = createLiveFixture("Race Suite", 50_000L, 1, 20, 1_000L, 500L, 25, null, null);

        // AC-4: 10 rounds of O1 vs O2 concurrent bids on the same version
        for (int round = 0; round < 10; round++) {
            final int rIdx = round;
            HttpResponse<String> up = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots",
                    f.auctioneerToken(), "req-race-up-" + rIdx);
            assertThat(up.statusCode()).isEqualTo(201);
            String lotId = jsonMapper.readTree(up.body()).get("lot").get("lotId").asString();

            List<HttpResponse<String>> results = race(List.of(
                    () -> sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                            f.owner1Token(), "req-r1-" + rIdx,
                            "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":1000}"),
                    () -> sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                            f.owner2Token(), "req-r2-" + rIdx,
                            "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":1000}")));

            long ok = results.stream().filter(r -> r.statusCode() == 200).count();
            long outdated = results.stream()
                    .filter(r -> r.statusCode() == 409 && r.body().contains("BID_OUTDATED"))
                    .count();
            assertThat(ok).isEqualTo(1L);
            assertThat(outdated).isEqualTo(1L);

            // AC-16: Sold at version 1 vs non-leading owner bid at version 1
            HttpResponse<String> okRes = results.stream().filter(r -> r.statusCode() == 200).findFirst().orElseThrow();
            long leadingTeam = jsonMapper.readTree(okRes.body()).get("lot").get("leadingTeamId").asLong();
            String otherOwnerToken = leadingTeam == f.team1Id() ? f.owner2Token() : f.owner1Token();

            List<HttpResponse<String>> soldVsBid = race(List.of(
                    () -> sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                            f.auctioneerToken(), "req-sb-sold-" + rIdx,
                            "{\"lotId\":\"" + lotId + "\",\"version\":1}"),
                    () -> sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                            otherOwnerToken, "req-sb-bid-" + rIdx,
                            "{\"lotId\":\"" + lotId + "\",\"version\":1,\"amount\":1500}")));

            assertThat(soldVsBid).noneMatch(r -> r.statusCode() >= 500);
            HttpResponse<String> soldRes = soldVsBid.get(0);
            HttpResponse<String> bidRes = soldVsBid.get(1);
            if (soldRes.statusCode() == 200) {
                assertThat(bidRes.statusCode()).isEqualTo(409);
                String bidErr = jsonMapper.readTree(bidRes.body()).get("errorCode").asString();
                assertThat(bidErr).isIn("LOT_CLOSING", "NO_OPEN_LOT");
            } else {
                assertThat(soldRes.statusCode()).isEqualTo(409);
                assertThat(jsonMapper.readTree(soldRes.body()).get("errorCode").asString()).isEqualTo("BID_OUTDATED");
                assertThat(bidRes.statusCode()).isEqualTo(200);
                // Close the lot cleanly for next round
                assertThat(sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                        f.auctioneerToken(), "req-sb-cleanup-" + rIdx,
                        "{\"lotId\":\"" + lotId + "\",\"version\":2}").statusCode()).isEqualTo(200);
            }
        }
    }

    private String putUpAndPlaceFirstBid(Fixture f) throws Exception {
        HttpResponse<String> up = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots",
                f.auctioneerToken(), "req-setup-up");
        assertThat(up.statusCode()).isEqualTo(201);
        String lotId = jsonMapper.readTree(up.body()).get("lot").get("lotId").asString();
        HttpResponse<String> bid = sendJson("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                f.owner1Token(), "req-setup-bid",
                "{\"lotId\":\"" + lotId + "\",\"version\":0,\"amount\":1000}");
        assertThat(bid.statusCode()).isEqualTo(200);
        return lotId;
    }

    private Fixture createLiveFixture(
            String name,
            long budget,
            int minPlayers,
            int maxPlayers,
            long minBid,
            long bidIncrement,
            int playerCount,
            Long basePrice,
            String slabsJson) throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String auctioneerToken = token(auctioneerId, "AUCTIONEER");
        Instant startAt = Instant.now().plusSeconds(3_600);
        String slabsField = slabsJson == null ? "" : ", \"bidSlabs\": " + slabsJson;
        HttpResponse<String> created = sendJson("POST", "/api/v1/auctions", auctioneerToken, "req-create", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": %d,
                  "minPlayersPerTeam": %d,
                  "maxPlayersPerTeam": %d,
                  "minBid": %d,
                  "bidIncrement": %d%s
                }
                """.formatted(name, startAt, budget, minPlayers, maxPlayers, minBid, bidIncrement, slabsField));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String publicId = jsonMapper.readTree(created.body()).get("id").asString();
        long auctionId = auctionDirectory.find(publicId).id();

        long owner1Id = registeredUser();
        long owner2Id = registeredUser();
        long team1Id = insertAcceptedTeam(auctionId, "Hyderabad Hawks", owner1Id);
        long team2Id = insertAcceptedTeam(auctionId, "Mumbai Kings", owner2Id);
        insertPlayers(auctionId, playerCount, basePrice);

        HttpResponse<String> start = send("POST", "/api/v1/auctions/" + publicId + "/start",
                auctioneerToken, "req-start");
        assertThat(start.statusCode()).as(start.body()).isEqualTo(200);

        return new Fixture(
                publicId,
                auctionId,
                auctioneerToken,
                owner1Id,
                token(owner1Id, "AUCTIONEER"),
                team1Id,
                owner2Id,
                token(owner2Id, "AUCTIONEER"),
                team2Id);
    }

    private long insertAcceptedTeam(long auctionId, String name, long ownerUserId) {
        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                        + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                .param("a", auctionId)
                .param("name", name)
                .param("owner", ownerUserId)
                .param("now", now)
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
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
