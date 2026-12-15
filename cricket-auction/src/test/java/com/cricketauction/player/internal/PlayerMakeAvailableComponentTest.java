package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.common.security.JwtProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Developer component test for FEAT-019 on real PostgreSQL:
 * BR-5 check order, DRAFT/COMPLETED 409 AUCTION_NOT_LIVE, non-UNSOLD 409 PLAYER_NOT_UNSOLD,
 * make-available -> edit flow, concurrent double-call, and final_log masking.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PlayerMakeAvailableComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_600_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9876900001L);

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

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void enforcesBr5CheckOrderEditAfterAvailableAndConcurrency(CapturedOutput output) throws Exception {
        String tokenA = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String tokenB = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String viewerToken = token(USER_SEQ.getAndIncrement(), "VIEWER");

        // DRAFT auction
        String draftAuction = createDraftAuction(tokenA, "Draft Cup");
        long draftPlayer = createPlayer(tokenA, draftAuction, "DraftP", null, 2_000L);

        // BR-5 check order: 401 -> 403 FORBIDDEN -> 404 AUCTION -> 403 NOT_OWNER -> 409 AUCTION_NOT_LIVE
        assertThat(send("POST", makeAvailablePath(draftAuction, "abc"), null, "req-ma-401").statusCode())
                .isEqualTo(401);
        HttpResponse<String> forbidden = send("POST", makeAvailablePath(draftAuction, "abc"),
                viewerToken, "req-ma-403-role");
        assertThat(forbidden.statusCode()).isEqualTo(403);
        assertThat(jsonMapper.readTree(forbidden.body()).get("errorCode").asString()).isEqualTo("FORBIDDEN");

        HttpResponse<String> unknownAuction = send("POST", makeAvailablePath("ZZZZZZZZZZZZ", "abc"),
                tokenB, "req-ma-404-auction");
        assertThat(unknownAuction.statusCode()).isEqualTo(404);
        assertThat(jsonMapper.readTree(unknownAuction.body()).get("errorCode").asString())
                .isEqualTo("AUCTION_NOT_FOUND");

        HttpResponse<String> notOwner = send("POST", makeAvailablePath(draftAuction, "abc"),
                tokenB, "req-ma-403-owner");
        assertThat(notOwner.statusCode()).isEqualTo(403);
        assertThat(jsonMapper.readTree(notOwner.body()).get("errorCode").asString())
                .isEqualTo("NOT_AUCTION_OWNER");

        // Invalid playerId in DRAFT still returns 409 AUCTION_NOT_LIVE first (BR-5)
        HttpResponse<String> draftNotLive = send("POST", makeAvailablePath(draftAuction, "abc"),
                tokenA, "req-ma-409-draft");
        assertThat(draftNotLive.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(draftNotLive.body()).get("errorCode").asString())
                .isEqualTo("AUCTION_NOT_LIVE");

        // LIVE auction with 7 players
        String liveAuction = createDraftAuction(tokenA, "Live Cup");
        long liveAuctionId = auctionDirectory.find(liveAuction).id();
        insertTwoAcceptedTeams(liveAuctionId);
        long p1 = createPlayer(tokenA, liveAuction, "Rohit", "9876500111", null);
        for (int i = 2; i <= 7; i++) {
            createPlayer(tokenA, liveAuction, "Extra" + i, null, null);
        }
        assertThat(send("POST", "/api/v1/auctions/" + liveAuction + "/start", tokenA, "req-ma-start").statusCode())
                .isEqualTo(200);

        // Non-numeric, 0, -1, unknown, and foreign player -> 404 PLAYER_NOT_FOUND
        for (String badId : List.of("abc", "0", "-1", "99999999", String.valueOf(draftPlayer))) {
            HttpResponse<String> notFound = send("POST", makeAvailablePath(liveAuction, badId),
                    tokenA, "req-ma-404-" + badId);
            assertThat(notFound.statusCode()).isEqualTo(404);
            assertThat(jsonMapper.readTree(notFound.body()).get("errorCode").asString())
                    .isEqualTo("PLAYER_NOT_FOUND");
        }

        // AVAILABLE player -> 409 PLAYER_NOT_UNSOLD
        HttpResponse<String> availErr = send("POST", makeAvailablePath(liveAuction, String.valueOf(p1)),
                tokenA, "req-ma-avail");
        assertThat(availErr.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(availErr.body()).get("errorCode").asString()).isEqualTo("PLAYER_NOT_UNSOLD");

        // Put up a lot -> IN_BIDDING player returns 409 PLAYER_NOT_UNSOLD
        HttpResponse<String> putUpRes = send("POST", "/api/v1/auctions/" + liveAuction + "/lots",
                tokenA, "req-ma-putup");
        assertThat(putUpRes.statusCode()).isEqualTo(201);
        JsonNode opened = jsonMapper.readTree(putUpRes.body());
        long lotPlayerId = opened.get("lot").get("player").get("id").asLong();
        String lotId = opened.get("lot").get("lotId").asString();

        HttpResponse<String> biddingErr = send("POST", makeAvailablePath(liveAuction, String.valueOf(lotPlayerId)),
                tokenA, "req-ma-inbidding");
        assertThat(biddingErr.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(biddingErr.body()).get("errorCode").asString()).isEqualTo("PLAYER_NOT_UNSOLD");

        // Mark unsold -> edit fails with 409 PLAYER_LOCKED (playerStatus=UNSOLD)
        HttpResponse<String> unsoldRes = sendJson("POST",
                "/api/v1/auctions/" + liveAuction + "/lots/current/unsold",
                tokenA, "req-ma-unsold",
                "{\"lotId\":\"" + lotId + "\",\"version\":0}");
        assertThat(unsoldRes.statusCode()).isEqualTo(200);

        HttpResponse<String> lockedEdit = sendJson("PUT",
                "/api/v1/auctions/" + liveAuction + "/players/" + lotPlayerId,
                tokenA, "req-ma-locked-edit",
                "{\"firstName\":\"Updated\",\"role\":\"BATSMAN\",\"basePrice\":2000,\"version\":2}");
        assertThat(lockedEdit.statusCode()).isEqualTo(409);
        JsonNode lockedJson = jsonMapper.readTree(lockedEdit.body());
        assertThat(lockedJson.get("errorCode").asString()).isEqualTo("PLAYER_LOCKED");
        assertThat(lockedJson.get("playerStatus").asString()).isEqualTo("UNSOLD");

        // Make available (concurrent double call: exactly one 200 and one 409 PLAYER_NOT_UNSOLD)
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Callable<HttpResponse<String>> call = () -> {
                ready.countDown();
                go.await();
                return send("POST", makeAvailablePath(liveAuction, String.valueOf(lotPlayerId)),
                        tokenA, "req-ma-concurrent");
            };
            Future<HttpResponse<String>> f1 = pool.submit(call);
            Future<HttpResponse<String>> f2 = pool.submit(call);
            ready.await();
            go.countDown();
            HttpResponse<String> r1 = f1.get();
            HttpResponse<String> r2 = f2.get();
            List<Integer> statuses = List.of(r1.statusCode(), r2.statusCode());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            HttpResponse<String> win = r1.statusCode() == 200 ? r1 : r2;
            HttpResponse<String> lose = r1.statusCode() == 409 ? r1 : r2;
            JsonNode winJson = jsonMapper.readTree(win.body());
            assertThat(winJson.get("status").asString()).isEqualTo("AVAILABLE");
            assertThat(winJson.get("version").asLong()).isEqualTo(3L);
            assertThat(jsonMapper.readTree(lose.body()).get("errorCode").asString()).isEqualTo("PLAYER_NOT_UNSOLD");
        }

        // Now edit succeeds (AC-3)
        HttpResponse<String> edited = sendJson("PUT",
                "/api/v1/auctions/" + liveAuction + "/players/" + lotPlayerId,
                tokenA, "req-ma-edit-ok",
                "{\"firstName\":\"Updated\",\"role\":\"BATSMAN\",\"basePrice\":2000,\"version\":3}");
        assertThat(edited.statusCode()).isEqualTo(200);
        assertThat(jsonMapper.readTree(edited.body()).get("basePrice").asLong()).isEqualTo(2000L);

        // Complete auction -> every non-sold player becomes UNSOLD, yet make-available returns 409 AUCTION_NOT_LIVE
        assertThat(send("POST", "/api/v1/auctions/" + liveAuction + "/complete", tokenA, "req-ma-complete")
                .statusCode()).isEqualTo(200);
        HttpResponse<String> completedErr = send("POST", makeAvailablePath(liveAuction, String.valueOf(lotPlayerId)),
                tokenA, "req-ma-completed-409");
        assertThat(completedErr.statusCode()).isEqualTo(409);
        assertThat(jsonMapper.readTree(completedErr.body()).get("errorCode").asString()).isEqualTo("AUCTION_NOT_LIVE");

        // FinalLog records player.made-available without raw phone
        List<String> maLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"") && l.contains("\"req-ma-concurrent\"")
                        && l.contains("\"status\":200"))
                .toList();
        assertThat(maLogs).singleElement().satisfies(l -> assertThat(l)
                .contains("\"name\":\"player.made-available\"")
                .doesNotContain("9876500111"));
    }

    private static String makeAvailablePath(String auctionId, String playerId) {
        return "/api/v1/auctions/" + auctionId + "/players/" + playerId + "/make-available";
    }

    private String createDraftAuction(String token, String name) throws Exception {
        Instant startAt = Instant.now().plusSeconds(3_600);
        HttpResponse<String> res = sendJson("POST", "/api/v1/auctions", token, "req-create-a", """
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
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        return jsonMapper.readTree(res.body()).get("id").asString();
    }

    private long createPlayer(String token, String auctionId, String firstName, String phone, Long basePrice)
            throws Exception {
        String phoneField = phone == null ? "" : ",\"phone\":\"" + phone + "\"";
        String priceField = basePrice == null ? "" : ",\"basePrice\":" + basePrice;
        HttpResponse<String> res = sendJson("POST", "/api/v1/auctions/" + auctionId + "/players", token,
                "req-create-p",
                "{\"firstName\":\"" + firstName + "\",\"role\":\"BATSMAN\"" + phoneField + priceField + "}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        return jsonMapper.readTree(res.body()).get("id").asLong();
    }

    private void insertTwoAcceptedTeams(long auctionId) {
        Timestamp now = Timestamp.from(Instant.now());
        for (String teamName : List.of("Team Alpha", "Team Beta")) {
            long owner = registeredUser();
            jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                            + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                    .param("a", auctionId).param("name", teamName).param("owner", owner).param("now", now).update();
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
