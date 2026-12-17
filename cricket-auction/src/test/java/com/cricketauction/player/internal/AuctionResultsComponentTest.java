package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
 * Developer component test for FEAT-015 on real PostgreSQL:
 * BR-8 check order (401 -> 400 -> 404 -> 409), direct SOLD row inserts covering ordering,
 * cross-page ranks, ties on soldPrice / soldAt / id, UNSOLD rows, empty MVP, public/owner parity,
 * absence of basePrice/phone, and {@link TeamDirectory#findAll(long)} with/without logo.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class AuctionResultsComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_700_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9877100001L);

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
    TeamDirectory teamDirectory;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void enforcesCheckOrderAndRendersOrderedPagedResultsAndTeamLogos() throws Exception {
        String tokenA = token(USER_SEQ.getAndIncrement(), "AUCTIONEER", 900);
        String tokenAEmpty = token(USER_SEQ.getAndIncrement(), "AUCTIONEER", 900);
        String tokenAFull = token(USER_SEQ.getAndIncrement(), "AUCTIONEER", 900);
        String tokenB = token(USER_SEQ.getAndIncrement(), "VIEWER", 900);
        String expiredToken = token(USER_SEQ.getAndIncrement(), "VIEWER", -120);

        // DRAFT auction
        String draftPublicId = createDraftAuction(tokenA, "Results Draft Cup");

        // BR-8 step 1: 401 (malformed & expired) before 400 paging / 404 / 409
        for (String badToken : List.of("abc.def.ghi", expiredToken)) {
            HttpResponse<String> r401 = get("/api/v1/auctions/ZZZZZZZZZZZZ/results/mvp?page=-1", badToken);
            assertThat(r401.statusCode()).isEqualTo(401);
            assertThat(jsonMapper.readTree(r401.body()).get("errorCode").asString()).isEqualTo("UNAUTHENTICATED");
        }

        // BR-8 step 2: 400 VALIDATION_FAILED before 404 / 409
        for (String endpoint : List.of("mvp", "players")) {
            HttpResponse<String> badPage = get("/api/v1/auctions/ZZZZZZZZZZZZ/results/" + endpoint + "?page=x", null);
            assertThat(badPage.statusCode()).isEqualTo(400);
            JsonNode badPageJson = jsonMapper.readTree(badPage.body());
            assertThat(badPageJson.get("errorCode").asString()).isEqualTo("VALIDATION_FAILED");
            assertThat(badPageJson.get("fieldErrors").get(0).get("field").asString()).isEqualTo("page");

            HttpResponse<String> badSize = get("/api/v1/auctions/" + draftPublicId + "/results/" + endpoint + "?size=101",
                    tokenA);
            assertThat(badSize.statusCode()).isEqualTo(400);
            JsonNode badSizeJson = jsonMapper.readTree(badSize.body());
            assertThat(badSizeJson.get("errorCode").asString()).isEqualTo("VALIDATION_FAILED");
            assertThat(badSizeJson.get("fieldErrors").get(0).get("field").asString()).isEqualTo("size");
        }

        // BR-8 step 3: 404 AUCTION_NOT_FOUND (unknown 12-char id and numeric "1")
        for (String unknownId : List.of("Zz9Yy8Xx7Ww6", "1")) {
            for (String endpoint : List.of("mvp", "players")) {
                HttpResponse<String> r404 = get("/api/v1/auctions/" + unknownId + "/results/" + endpoint, null);
                assertThat(r404.statusCode()).isEqualTo(404);
                assertThat(jsonMapper.readTree(r404.body()).get("errorCode").asString()).isEqualTo("AUCTION_NOT_FOUND");
            }
        }

        // BR-8 step 4: 409 AUCTION_NOT_COMPLETED on DRAFT
        for (String endpoint : List.of("mvp", "players")) {
            assertNotCompleted(get("/api/v1/auctions/" + draftPublicId + "/results/" + endpoint, null));
        }

        // LIVE auction -> 409 AUCTION_NOT_COMPLETED
        String livePublicId = createDraftAuction(tokenA, "Results Live Cup");
        long liveId = auctionDirectory.find(livePublicId).id();
        insertTwoTeams(liveId);
        for (int i = 1; i <= 4; i++) {
            createPlayer(tokenA, livePublicId, "LiveP" + i, null, null, 2_000L);
        }
        assertThat(post("/api/v1/auctions/" + livePublicId + "/start", tokenA).statusCode()).isEqualTo(200);
        for (String endpoint : List.of("mvp", "players")) {
            assertNotCompleted(get("/api/v1/auctions/" + livePublicId + "/results/" + endpoint, tokenA));
        }

        // Completed auction with NO sold players -> empty MVP, all UNSOLD players
        String emptyPublicId = createDraftAuction(tokenAEmpty, "Empty Completed Cup");
        long emptyId = auctionDirectory.find(emptyPublicId).id();
        insertTwoTeams(emptyId);
        long ep1 = createPlayer(tokenAEmpty, emptyPublicId, "UnsoldOne", null, "9876500001", 2_000L);
        long ep2 = createPlayer(tokenAEmpty, emptyPublicId, "UnsoldTwo", "Last", null, null);
        createPlayer(tokenAEmpty, emptyPublicId, "UnsoldThree", null, null, 1_000L);
        createPlayer(tokenAEmpty, emptyPublicId, "UnsoldFour", null, null, 1_000L);
        assertThat(post("/api/v1/auctions/" + emptyPublicId + "/start", tokenAEmpty).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/auctions/" + emptyPublicId + "/complete", tokenAEmpty).statusCode()).isEqualTo(200);

        HttpResponse<String> emptyMvp = get("/api/v1/auctions/" + emptyPublicId + "/results/mvp", null);
        assertThat(emptyMvp.statusCode()).isEqualTo(200);
        JsonNode emptyMvpJson = jsonMapper.readTree(emptyMvp.body());
        assertThat(emptyMvpJson.get("items")).isEmpty();
        assertThat(emptyMvpJson.get("page").asInt()).isZero();
        assertThat(emptyMvpJson.get("size").asInt()).isEqualTo(20);
        assertThat(emptyMvpJson.get("totalElements").asLong()).isZero();

        HttpResponse<String> emptyPlayers = get("/api/v1/auctions/" + emptyPublicId + "/results/players", tokenAEmpty);
        assertThat(emptyPlayers.statusCode()).isEqualTo(200);
        JsonNode emptyPlayersJson = jsonMapper.readTree(emptyPlayers.body());
        assertThat(emptyPlayersJson.get("totalElements").asLong()).isEqualTo(4L);
        assertThat(emptyPlayersJson.get("items").get(0).get("playerId").asLong()).isEqualTo(ep1);
        assertThat(emptyPlayersJson.get("items").get(0).get("result").asString()).isEqualTo("UNSOLD");
        assertThat(emptyPlayersJson.get("items").get(0).get("soldPrice").isNull()).isTrue();
        assertThat(emptyPlayersJson.get("items").get(0).get("soldTeam").isNull()).isTrue();
        assertThat(emptyPlayersJson.get("items").get(0).has("basePrice")).isFalse();
        assertThat(emptyPlayersJson.get("items").get(0).has("phone")).isFalse();
        assertThat(emptyPlayersJson.get("items").get(1).get("playerId").asLong()).isEqualTo(ep2);
        assertThat(emptyPlayersJson.get("items").get(1).get("lastName").asString()).isEqualTo("Last");

        // Full ordering, ties, cross-page ranks, TeamDirectory.findAll, photo & logo URLs
        String fullPublicId = createDraftAuction(tokenAFull, "Full Results Cup");
        long fullId = auctionDirectory.find(fullPublicId).id();
        List<Long> teamIds = insertTwoTeams(fullId);
        long t1 = teamIds.get(0);
        long t2 = teamIds.get(1);
        jdbc.sql("UPDATE team_team SET logo_key = :key, logo_content_type = 'image/png' WHERE id = :id")
                .param("key", "teams/" + fullId + "/" + t1 + "/logo.png")
                .param("id", t1)
                .update();

        long p1 = createPlayer(tokenAFull, fullPublicId, "PlayerOne", "Alpha", "9876511111", 50_000L);
        long p2 = createPlayer(tokenAFull, fullPublicId, "PlayerTwo", null, "9876522222", 80_000L);
        long p3 = createPlayer(tokenAFull, fullPublicId, "PlayerThree", "Gamma", null, 50_000L);
        long p4 = createPlayer(tokenAFull, fullPublicId, "PlayerFour", "Delta", null, 50_000L);
        long p5 = createPlayer(tokenAFull, fullPublicId, "PlayerFive", null, null, 20_000L);
        long p6 = createPlayer(tokenAFull, fullPublicId, "PlayerSix", "Unsold", "9876566666", 1_000L);

        jdbc.sql("UPDATE player_player SET photo_key = :key, photo_content_type = 'image/jpeg' WHERE id = :id")
                .param("key", "players/" + fullId + "/" + p2 + "/photo.jpg")
                .param("id", p2)
                .update();

        assertThat(post("/api/v1/auctions/" + fullPublicId + "/start", tokenAFull).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/auctions/" + fullPublicId + "/complete", tokenAFull).statusCode()).isEqualTo(200);

        // Direct SOLD row inserts/updates covering soldPrice DESC, soldAt ASC, id ASC
        Instant tEarlier = Instant.parse("2026-12-15T12:00:00Z");
        Instant tLater = Instant.parse("2026-12-15T12:05:00Z");
        Instant tLatest = Instant.parse("2026-12-15T12:10:00Z");
        markSold(p2, t2, 80_000L, tLatest);
        markSold(p1, t1, 50_000L, tEarlier); // tie price 50k, tie soldAt tEarlier, smaller id (p1 < p3)
        markSold(p3, t2, 50_000L, tEarlier); // tie price 50k, tie soldAt tEarlier, larger id
        markSold(p4, t1, 50_000L, tLater);   // tie price 50k, later soldAt
        markSold(p5, t2, 20_000L, tEarlier);

        // Verify TeamDirectory.findAll directly
        Map<Long, TeamSummary> teams = teamDirectory.findAll(fullId);
        assertThat(teams).containsOnlyKeys(t1, t2);
        assertThat(teams.get(t1).logoUrl()).isEqualTo("/api/v1/auctions/" + fullPublicId + "/teams/" + t1 + "/logo");
        assertThat(teams.get(t2).logoUrl()).isNull();

        // MVP page 0 (size 2): rank 1 = p2 (80k, T2 no logo), rank 2 = p1 (50k @ tEarlier, id p1, T1 with logo)
        HttpResponse<String> mvp0Anon = get("/api/v1/auctions/" + fullPublicId + "/results/mvp?page=0&size=2", null);
        HttpResponse<String> mvp0Viewer = get("/api/v1/auctions/" + fullPublicId + "/results/mvp?page=0&size=2", tokenB);
        assertThat(mvp0Anon.statusCode()).isEqualTo(200);
        assertThat(mvp0Anon.body()).isEqualTo(mvp0Viewer.body());

        JsonNode m0 = jsonMapper.readTree(mvp0Anon.body());
        assertThat(m0.get("page").asInt()).isZero();
        assertThat(m0.get("size").asInt()).isEqualTo(2);
        assertThat(m0.get("totalElements").asLong()).isEqualTo(5L);
        assertThat(m0.get("items")).hasSize(2);
        assertThat(m0.get("items").get(0).get("rank").asLong()).isEqualTo(1L);
        assertThat(m0.get("items").get(0).get("playerId").asLong()).isEqualTo(p2);
        assertThat(m0.get("items").get(0).get("lastName").isNull()).isTrue();
        assertThat(m0.get("items").get(0).get("photoUrl").asString())
                .isEqualTo("/api/v1/auctions/" + fullPublicId + "/players/" + p2 + "/photo");
        assertThat(m0.get("items").get(0).get("soldTeam").get("logoUrl").isNull()).isTrue();
        assertThat(m0.get("items").get(0).has("basePrice")).isFalse();
        assertThat(m0.get("items").get(0).has("phone")).isFalse();

        assertThat(m0.get("items").get(1).get("rank").asLong()).isEqualTo(2L);
        assertThat(m0.get("items").get(1).get("playerId").asLong()).isEqualTo(p1);
        assertThat(m0.get("items").get(1).get("soldTeam").get("id").asLong()).isEqualTo(t1);
        assertThat(m0.get("items").get(1).get("soldTeam").get("logoUrl").asString())
                .isEqualTo("/api/v1/auctions/" + fullPublicId + "/teams/" + t1 + "/logo");

        // MVP page 1 (size 2): rank 3 = p3 (tie price & soldAt, larger id), rank 4 = p4 (tie price, later soldAt)
        JsonNode m1 = jsonMapper.readTree(
                get("/api/v1/auctions/" + fullPublicId + "/results/mvp?page=1&size=2", null).body());
        assertThat(m1.get("items")).hasSize(2);
        assertThat(m1.get("items").get(0).get("rank").asLong()).isEqualTo(3L);
        assertThat(m1.get("items").get(0).get("playerId").asLong()).isEqualTo(p3);
        assertThat(m1.get("items").get(1).get("rank").asLong()).isEqualTo(4L);
        assertThat(m1.get("items").get(1).get("playerId").asLong()).isEqualTo(p4);

        // MVP page 2 (size 2): rank 5 = p5
        JsonNode m2 = jsonMapper.readTree(
                get("/api/v1/auctions/" + fullPublicId + "/results/mvp?page=2&size=2", null).body());
        assertThat(m2.get("items")).hasSize(1);
        assertThat(m2.get("items").get(0).get("rank").asLong()).isEqualTo(5L);
        assertThat(m2.get("items").get(0).get("playerId").asLong()).isEqualTo(p5);

        // MVP page 3 (past end): empty items, totalElements=5
        JsonNode m3 = jsonMapper.readTree(
                get("/api/v1/auctions/" + fullPublicId + "/results/mvp?page=3&size=2", null).body());
        assertThat(m3.get("items")).isEmpty();
        assertThat(m3.get("totalElements").asLong()).isEqualTo(5L);

        // All players (owner vs anonymous identical, creation order p1..p6, p6 UNSOLD, no basePrice/phone)
        HttpResponse<String> allOwner = get("/api/v1/auctions/" + fullPublicId + "/results/players", tokenAFull);
        HttpResponse<String> allAnon = get("/api/v1/auctions/" + fullPublicId + "/results/players", null);
        assertThat(allOwner.statusCode()).isEqualTo(200);
        assertThat(allOwner.body()).isEqualTo(allAnon.body());

        JsonNode allJson = jsonMapper.readTree(allAnon.body());
        assertThat(allJson.get("totalElements").asLong()).isEqualTo(6L);
        assertThat(allJson.get("items")).hasSize(6);
        List<Long> expectedIds = List.of(p1, p2, p3, p4, p5, p6);
        for (int i = 0; i < expectedIds.size(); i++) {
            JsonNode item = allJson.get("items").get(i);
            assertThat(item.get("playerId").asLong()).isEqualTo(expectedIds.get(i));
            assertThat(item.has("basePrice")).isFalse();
            assertThat(item.has("phone")).isFalse();
        }
        assertThat(allJson.get("items").get(5).get("result").asString()).isEqualTo("UNSOLD");
        assertThat(allJson.get("items").get(5).get("soldPrice").isNull()).isTrue();
        assertThat(allJson.get("items").get(5).get("soldTeam").isNull()).isTrue();
    }

    private void assertNotCompleted(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(409);
        JsonNode json = jsonMapper.readTree(response.body());
        assertThat(json.get("type").asString()).isEqualTo("https://cricketauction.dev/problems/auction-not-completed");
        assertThat(json.get("title").asString()).isEqualTo("Conflict");
        assertThat(json.get("status").asInt()).isEqualTo(409);
        assertThat(json.get("detail").asString()).isEqualTo("Results are available after the auction is completed.");
        assertThat(json.get("errorCode").asString()).isEqualTo("AUCTION_NOT_COMPLETED");
        assertThat(json.get("requestId").asString()).isNotBlank();
    }

    private void markSold(long playerId, long teamId, long price, Instant soldAt) {
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = :price, sold_team_id = :teamId, "
                        + "sold_at = :soldAt, version = version + 1, updated_at = :soldAt WHERE id = :id")
                .param("price", price)
                .param("teamId", teamId)
                .param("soldAt", Timestamp.from(soldAt))
                .param("id", playerId)
                .update();
    }

    private String createDraftAuction(String token, String name) throws Exception {
        Instant startAt = Instant.now().plusSeconds(3_600);
        HttpResponse<String> res = sendJson("POST", "/api/v1/auctions", token, """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 200000,
                  "minPlayersPerTeam": 1,
                  "maxPlayersPerTeam": 3,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(name, startAt));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        return jsonMapper.readTree(res.body()).get("id").asString();
    }

    private long createPlayer(
            String token, String auctionId, String firstName, String lastName, String phone, Long basePrice)
            throws Exception {
        String lastField = lastName == null ? "" : ",\"lastName\":\"" + lastName + "\"";
        String phoneField = phone == null ? "" : ",\"phone\":\"" + phone + "\"";
        String priceField = basePrice == null ? "" : ",\"basePrice\":" + basePrice;
        HttpResponse<String> res = sendJson("POST", "/api/v1/auctions/" + auctionId + "/players", token,
                "{\"firstName\":\"" + firstName + "\",\"role\":\"BATSMAN\""
                        + lastField + phoneField + priceField + "}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        return jsonMapper.readTree(res.body()).get("id").asLong();
    }

    private List<Long> insertTwoTeams(long auctionId) {
        Timestamp now = Timestamp.from(Instant.now());
        long id1 = insertTeam(auctionId, "Hyderabad Hawks", now);
        long id2 = insertTeam(auctionId, "Mumbai Kings", now);
        return List.of(id1, id2);
    }

    private long insertTeam(long auctionId, String name, Timestamp now) {
        long owner = registeredUser();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                        + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                .param("a", auctionId).param("name", name).param("owner", owner).param("now", now)
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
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

    private HttpResponse<String> get(String path, String token) throws Exception {
        return sendJson("GET", path, token, null);
    }

    private HttpResponse<String> post(String path, String token) throws Exception {
        return sendJson("POST", path, token, null);
    }

    private HttpResponse<String> sendJson(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", "req-res-test");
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

    private String token(long userId, String role, long ttlSeconds) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(userId))
                .issuedAt(now.minusSeconds(300))
                .expiresAt(now.plusSeconds(ttlSeconds))
                .claim("roles", List.of(role))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
