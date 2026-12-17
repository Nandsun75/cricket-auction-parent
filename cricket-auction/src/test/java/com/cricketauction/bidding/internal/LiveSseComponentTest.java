package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.bidding.LiveEventPublisher;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.player.PlayerMadeAvailable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Developer component tests for FEAT-018 on real PostgreSQL:
 * default 15s heartbeat config, lot-restarted after cleared memory, seq isolation per auction,
 * player-available broadcast hook, auction-completed stream closure, COMPLETED non-caching,
 * and one final_log per stream without buffering SSE frames.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class LiveSseComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_300_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9876700001L);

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

    @Autowired
    LiveSseProperties sseProperties;

    @Autowired
    LiveEventPublisher liveEventPublisher;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    TransactionTemplate tx;

    private final HttpClient http = HttpClient.newHttpClient();

    private record Fixture(
            String publicId,
            long auctionId,
            String auctioneerToken,
            String owner1Token,
            long team1Id) {
    }

    @Test
    void defaultHeartbeatConfigIs15Seconds() {
        assertThat(sseProperties.heartbeatInterval()).isEqualTo(Duration.ofSeconds(15));
        assertThat(sseProperties.maxConnectionsPerAuction()).isEqualTo(1000);
        assertThat(sseProperties.maxConnectionsPerInstance()).isEqualTo(5000);
    }

    @Test
    void lotRestartedPlayerAvailableSeqIsolationCompletedAndSingleFinalLogPerStream(CapturedOutput output)
            throws Exception {
        Fixture a = createLiveFixture("SSE Auction A", 7);
        Fixture b = createLiveFixture("SSE Auction B", 7);

        try (SseTestClient streamA = SseTestClient.connect(http, port,
                     "/api/v1/auctions/" + a.publicId() + "/live", "req-sse-a1");
             SseTestClient streamB = SseTestClient.connect(http, port,
                     "/api/v1/auctions/" + b.publicId() + "/live", "req-sse-b1")) {
            assertThat(streamA.statusCode()).isEqualTo(200);
            assertThat(streamA.contentType()).contains("text/event-stream");
            assertThat(streamB.statusCode()).isEqualTo(200);

            SseTestClient.Frame snapA = streamA.nextEvent(5, TimeUnit.SECONDS);
            assertThat(snapA.event()).isEqualTo("snapshot");
            assertThat(snapA.id()).isEqualTo("0");
            assertThat(jsonMapper.readTree(snapA.data()).get("auctionStatus").asString()).isEqualTo("LIVE");

            SseTestClient.Frame snapB = streamB.nextEvent(5, TimeUnit.SECONDS);
            assertThat(snapB.event()).isEqualTo("snapshot");
            assertThat(snapB.id()).isEqualTo("0");

            // Put up on A (seq=1) and B (seq=1) -> seq isolated per auction
            HttpResponse<String> upA = send("POST", "/api/v1/auctions/" + a.publicId() + "/lots",
                    a.auctioneerToken(), "req-sse-up-a");
            assertThat(upA.statusCode()).isEqualTo(201);
            String lotA1 = jsonMapper.readTree(upA.body()).get("lot").get("lotId").asString();
            long playerA1 = jsonMapper.readTree(upA.body()).get("lot").get("player").get("id").asLong();

            SseTestClient.Frame openedA = streamA.nextEvent(5, TimeUnit.SECONDS);
            assertThat(openedA.event()).isEqualTo("lot-opened");
            assertThat(openedA.id()).isEqualTo("1");
            JsonNode openedAJson = jsonMapper.readTree(openedA.data());
            assertThat(openedAJson.get("seq").asLong()).isEqualTo(1L);
            assertThat(openedAJson.get("lot").get("lotId").asString()).isEqualTo(lotA1);
            assertThat(openedAJson.has("auctionStatus")).isFalse();

            HttpResponse<String> upB = send("POST", "/api/v1/auctions/" + b.publicId() + "/lots",
                    b.auctioneerToken(), "req-sse-up-b");
            assertThat(upB.statusCode()).isEqualTo(201);

            SseTestClient.Frame openedB = streamB.nextEvent(5, TimeUnit.SECONDS);
            assertThat(openedB.event()).isEqualTo("lot-opened");
            assertThat(openedB.id()).isEqualTo("1");
            assertThat(jsonMapper.readTree(openedB.data()).get("seq").asLong()).isEqualTo(1L);

            // Simulate cleared JVM memory while playerA1 is IN_BIDDING -> GET /live/state triggers lot-restarted
            store.clearForTest();
            HttpResponse<String> recoveredState = send("GET", "/api/v1/auctions/" + a.publicId() + "/live/state",
                    null, "req-sse-recover");
            assertThat(recoveredState.statusCode()).isEqualTo(200);
            String restartedLotId = jsonMapper.readTree(recoveredState.body()).get("lot").get("lotId").asString();
            assertThat(restartedLotId).isNotEqualTo(lotA1);

            SseTestClient.Frame restarted = streamA.nextEvent(5, TimeUnit.SECONDS);
            assertThat(restarted.event()).isEqualTo("lot-restarted");
            assertThat(restarted.id()).isEqualTo("1");
            JsonNode restartedJson = jsonMapper.readTree(restarted.data());
            assertThat(restartedJson.get("seq").asLong()).isEqualTo(1L);
            assertThat(restartedJson.get("lot").get("lotId").asString()).isEqualTo(restartedLotId);
            assertThat(restartedJson.get("lot").get("version").asLong()).isZero();
            assertThat(restartedJson.get("lot").get("bids")).isEmpty();

            // Mark restarted lot unsold -> seq=2 on A
            HttpResponse<String> unsoldRes = sendJson("POST",
                    "/api/v1/auctions/" + a.publicId() + "/lots/current/unsold",
                    a.auctioneerToken(), "req-sse-unsold-a",
                    "{\"lotId\":\"" + restartedLotId + "\",\"version\":0}");
            assertThat(unsoldRes.statusCode()).isEqualTo(200);

            SseTestClient.Frame unsoldFrame = streamA.nextEvent(5, TimeUnit.SECONDS);
            assertThat(unsoldFrame.event()).isEqualTo("unsold");
            assertThat(unsoldFrame.id()).isEqualTo("2");
            JsonNode unsoldJson = jsonMapper.readTree(unsoldFrame.data());
            assertThat(unsoldJson.get("seq").asLong()).isEqualTo(2L);
            assertThat(unsoldJson.get("playerId").asLong()).isEqualTo(playerA1);
            assertThat(unsoldJson.get("teams").get(0).get("maxBid").isNull()).isTrue();
            assertThat(unsoldJson.get("teams").get(0).get("canBid").isNull()).isTrue();

            // Rolled-back PlayerMadeAvailable must NOT emit any SSE frame
            tx.executeWithoutResult(status -> {
                events.publishEvent(new PlayerMadeAvailable(a.auctionId(), playerA1));
                status.setRollbackOnly();
            });

            // Make unsold player available via real endpoint -> AFTER_COMMIT fires player-available (seq=3)
            HttpResponse<String> makeAvailableRes = send("POST",
                    "/api/v1/auctions/" + a.publicId() + "/players/" + playerA1 + "/make-available",
                    a.auctioneerToken(), "req-sse-make-avail");
            assertThat(makeAvailableRes.statusCode()).isEqualTo(200);
            assertThat(jsonMapper.readTree(makeAvailableRes.body()).get("status").asString()).isEqualTo("AVAILABLE");

            SseTestClient.Frame availableFrame = streamA.nextEvent(5, TimeUnit.SECONDS);
            assertThat(availableFrame.event()).isEqualTo("player-available");
            assertThat(availableFrame.id()).isEqualTo("3");
            JsonNode availableJson = jsonMapper.readTree(availableFrame.data());
            assertThat(availableJson.get("seq").asLong()).isEqualTo(3L);
            assertThat(availableJson.get("playerId").asLong()).isEqualTo(playerA1);
            assertThat(availableJson.get("counts").get("available").asInt()).isEqualTo(7);
            assertThat(availableJson.get("counts").get("unsold").asInt()).isZero();

            // Live state is immediately consistent
            HttpResponse<String> afterMakeAvailableState = send("GET",
                    "/api/v1/auctions/" + a.publicId() + "/live/state", null, "req-sse-state-after-avail");
            assertThat(afterMakeAvailableState.statusCode()).isEqualTo(200);
            JsonNode stateCounts = jsonMapper.readTree(afterMakeAvailableState.body()).get("counts");
            assertThat(stateCounts.get("available").asInt()).isEqualTo(7);
            assertThat(stateCounts.get("unsold").asInt()).isZero();

            // Complete auction A -> receives auction-completed (seq=4) and closes stream cleanly
            HttpResponse<String> completeA = send("POST", "/api/v1/auctions/" + a.publicId() + "/complete",
                    a.auctioneerToken(), "req-sse-complete-a");
            assertThat(completeA.statusCode()).isEqualTo(200);

            SseTestClient.Frame completedFrame = streamA.nextEvent(5, TimeUnit.SECONDS);
            assertThat(completedFrame.event()).isEqualTo("auction-completed");
            assertThat(completedFrame.id()).isEqualTo("4");
            JsonNode completedJson = jsonMapper.readTree(completedFrame.data());
            assertThat(completedJson.get("seq").asLong()).isEqualTo(4L);
            assertThat(completedJson.get("auctionStatus").asString()).isEqualTo("COMPLETED");
            assertThat(completedJson.has("completedAt")).isTrue();
            assertThat(completedJson.get("counts").get("unsold").asInt()).isEqualTo(7);
            assertThat(streamA.awaitEof(5, TimeUnit.SECONDS)).isTrue();
            assertThat(store.get(a.auctionId())).isNull();
        }

        // Open new stream on COMPLETED auction A -> snapshot only, ends immediately, not cached in memory
        try (SseTestClient completedClient = SseTestClient.connect(http, port,
                "/api/v1/auctions/" + a.publicId() + "/live", "req-sse-completed")) {
            assertThat(completedClient.statusCode()).isEqualTo(200);
            SseTestClient.Frame snap = completedClient.nextEvent(5, TimeUnit.SECONDS);
            assertThat(snap.event()).isEqualTo("snapshot");
            assertThat(jsonMapper.readTree(snap.data()).get("auctionStatus").asString()).isEqualTo("COMPLETED");
            assertThat(completedClient.awaitEof(5, TimeUnit.SECONDS)).isTrue();
            assertThat(store.get(a.auctionId())).isNull();
        }

        // 404 with Accept: text/event-stream returns application/problem+json and 1 final_log
        HttpResponse<String> notFound = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auctions/ZZZZZZZZZZZZ/live"))
                        .header("Accept", "text/event-stream")
                        .header("X-Request-Id", "req-sse-404")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(notFound.statusCode()).isEqualTo(404);
        assertThat(notFound.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(jsonMapper.readTree(notFound.body()).get("errorCode").asString()).isEqualTo("AUCTION_NOT_FOUND");

        // Verify strictly 1 final_log per closed stream and zero SSE event payload leakage in final_log
        Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> {
            assertSingleFinalLog(output, "req-sse-a1", 200);
            assertSingleFinalLog(output, "req-sse-completed", 200);
            assertSingleFinalLog(output, "req-sse-404", 404);
        });
    }

    private static void assertSingleFinalLog(CapturedOutput output, String requestId, int expectedStatus) {
        List<String> matching = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"") && l.contains("\"" + requestId + "\""))
                .toList();
        assertThat(matching).hasSize(1);
        assertThat(matching.getFirst())
                .contains("\"status\":" + expectedStatus)
                .doesNotContain("auction-completed")
                .doesNotContain("lot-restarted");
    }

    private Fixture createLiveFixture(String name, int playerCount) throws Exception {
        long auctioneerId = USER_SEQ.getAndIncrement();
        String auctioneerToken = token(auctioneerId, "AUCTIONEER");
        Instant startAt = Instant.now().plusSeconds(3_600);
        HttpResponse<String> created = sendJson("POST", "/api/v1/auctions", auctioneerToken, "req-create", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 15000,
                  "minPlayersPerTeam": 3,
                  "maxPlayersPerTeam": 4,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(name, startAt));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String publicId = jsonMapper.readTree(created.body()).get("id").asString();
        long auctionId = auctionDirectory.find(publicId).id();

        long owner1Id = registeredUser();
        long owner2Id = registeredUser();
        long team1Id = insertAcceptedTeam(auctionId, "Hyderabad Hawks", owner1Id);
        insertAcceptedTeam(auctionId, "Mumbai Kings", owner2Id);
        insertPlayers(auctionId, playerCount);

        HttpResponse<String> start = send("POST", "/api/v1/auctions/" + publicId + "/start",
                auctioneerToken, "req-start");
        assertThat(start.statusCode()).as(start.body()).isEqualTo(200);

        return new Fixture(publicId, auctionId, auctioneerToken, token(owner1Id, "AUCTIONEER"), team1Id);
    }

    private long insertAcceptedTeam(long auctionId, String name, long ownerUserId) {
        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                        + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                .param("a", auctionId).param("name", name).param("owner", ownerUserId)
                .param("now", now).update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    private void insertPlayers(long auctionId, int count) {
        Timestamp now = Timestamp.from(Instant.now());
        for (int i = 1; i <= count; i++) {
            jdbc.sql("INSERT INTO player_player(auction_id, first_name, last_name, role, base_price, created_at, updated_at) "
                            + "VALUES (:a, :fn, 'Test', 'BATSMAN', 1000, :now, :now)")
                    .param("a", auctionId).param("fn", "Player" + i).param("now", now).update();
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

    private HttpResponse<String> send(String method, String path, String token, String requestId) throws Exception {
        return sendJson(method, path, token, requestId, null);
    }

    private HttpResponse<String> sendJson(String method, String path, String token, String requestId, String json)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json));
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
