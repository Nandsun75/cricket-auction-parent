package com.cricketauction.bidding.internal;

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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
 * Developer component test for FEAT-020 on real PostgreSQL: real lots, bids and sales through the live
 * endpoints (FEAT-007, FEAT-023, FEAT-019), completion (FEAT-010), then the public player card:
 * sold / unsold / sold after an unsold lot / base price, check order (401, 404, 409, 404), no phone,
 * token parity, and a SOLD row without a saved lot answering 500.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PlayerCardComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_800_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9877200001L);
    private static final AtomicLong PLAYER_PHONE_SEQ = new AtomicLong(9811100001L);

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

    private record Fixture(
            String publicId,
            long auctionId,
            String auctioneerToken,
            String owner1Token,
            long team1Id,
            String owner2Token,
            long team2Id,
            List<Long> playerIds) {
    }

    @Test
    void cardsOfSoldUnsoldAndResoldPlayersAfterRealBiddingWithCheckOrderAndNoPhone() throws Exception {
        Fixture f = liveFixture("Card Cup", null);
        String base = "/api/v1/auctions/" + f.publicId() + "/results/players/";

        // DRAFT auction -> 409 (AC-5)
        String draftToken = token(USER_SEQ.getAndIncrement(), "AUCTIONEER", 900);
        String draftId = createAuction(draftToken, "Card Draft Cup");
        assertError(get("/api/v1/auctions/" + draftId + "/results/players/1", null), 409, "AUCTION_NOT_COMPLETED");
        // LIVE auction -> 409 before the player id is checked (AC-5, BR-7)
        for (String pid : List.of(String.valueOf(f.playerIds().getFirst()), "abc", "99999")) {
            assertError(get(base + pid, f.auctioneerToken()), 409, "AUCTION_NOT_COMPLETED");
        }

        // Lot 1: P gets O1 1,000 then O2 2,000 and is sold to T2 (AC-1)
        JsonNode lot1 = putUp(f);
        long p = lot1.get("player").get("id").asLong();
        String lot1Id = lot1.get("lotId").asString();
        bid(f, f.owner1Token(), lot1Id, 0, 1_000L);
        bid(f, f.owner2Token(), lot1Id, 1, 2_000L);
        sold(f, lot1Id, 2);

        // Lot 2: R is marked unsold, made available again (FEAT-019) ...
        JsonNode lot2 = putUp(f);
        long r = lot2.get("player").get("id").asLong();
        unsold(f, lot2.get("lotId").asString());
        HttpResponse<String> available = send("POST",
                "/api/v1/auctions/" + f.publicId() + "/players/" + r + "/make-available", f.auctioneerToken(), null);
        assertThat(available.statusCode()).as(available.body()).isEqualTo(200);

        // ... then sold with one bid from O1 (AC-3); any other player put up first is marked unsold for good.
        Set<Long> neverSold = new HashSet<>();
        boolean rSold = false;
        for (int i = 0; i < 3 && !rSold; i++) {
            JsonNode lot = putUp(f);
            long pid = lot.get("player").get("id").asLong();
            if (pid == r) {
                bid(f, f.owner1Token(), lot.get("lotId").asString(), 0, 1_000L);
                sold(f, lot.get("lotId").asString(), 1);
                rSold = true;
            } else {
                unsold(f, lot.get("lotId").asString());
                neverSold.add(pid);
            }
        }
        assertThat(rSold).isTrue();
        List<Long> others = new ArrayList<>(f.playerIds());
        others.removeAll(List.of(p, r));
        long q = others.getFirst();
        setPhoto(q);

        assertThat(send("POST", "/api/v1/auctions/" + f.publicId() + "/complete", f.auctioneerToken(), null)
                .statusCode()).isEqualTo(200);

        // AC-1: sold card, public
        HttpResponse<String> pRes = get(base + p, null);
        assertThat(pRes.statusCode()).as(pRes.body()).isEqualTo(200);
        JsonNode pCard = jsonMapper.readTree(pRes.body());
        assertThat(pCard.get("playerId").asLong()).isEqualTo(p);
        assertThat(pCard.get("result").asString()).isEqualTo("SOLD");
        assertThat(pCard.get("basePrice").isNull()).isTrue();
        assertThat(pCard.get("openingPrice").asLong()).isEqualTo(1_000L);
        assertThat(pCard.get("soldPrice").asLong()).isEqualTo(2_000L);
        assertThat(pCard.get("soldTeam").get("id").asLong()).isEqualTo(f.team2Id());
        assertThat(pCard.get("soldTeam").get("name").asString()).isEqualTo("Mumbai Kings");
        assertThat(pCard.get("soldTeam").get("logoUrl").isNull()).isTrue();
        assertThat(pCard.get("bidCount").asInt()).isEqualTo(2);
        JsonNode history = pCard.get("history");
        assertThat(history).hasSize(3);
        assertThat(history.get(0).get("type").asString()).isEqualTo("LOT_OPENED");
        assertThat(history.get(0).get("amount").asLong()).isEqualTo(1_000L);
        assertThat(history.get(1).get("type").asString()).isEqualTo("BID");
        assertThat(history.get(1).get("seq").asInt()).isEqualTo(1);
        assertThat(history.get(1).get("team").get("id").asLong()).isEqualTo(f.team1Id());
        assertThat(history.get(1).get("team").get("name").asString()).isEqualTo("Hyderabad Hawks");
        assertThat(history.get(1).get("team").has("logoUrl")).isFalse();
        assertThat(history.get(1).get("amount").asLong()).isEqualTo(1_000L);
        assertThat(history.get(2).get("seq").asInt()).isEqualTo(2);
        assertThat(history.get(2).get("team").get("id").asLong()).isEqualTo(f.team2Id());
        assertThat(history.get(2).get("amount").asLong()).isEqualTo(2_000L);
        Instant opened = Instant.parse(history.get(0).get("at").asString());
        Instant firstBid = Instant.parse(history.get(1).get("at").asString());
        Instant secondBid = Instant.parse(history.get(2).get("at").asString());
        assertThat(opened).isBeforeOrEqualTo(firstBid);
        assertThat(firstBid).isBeforeOrEqualTo(secondBid);
        assertThat(pCard.has("phone")).isFalse();
        // BR-3 / BR-4: exactly the listed keys, empty ones present as null
        assertThat(keys(pCard)).containsExactlyInAnyOrder(CARD_KEYS);
        assertThat(keys(pCard.get("soldTeam"))).containsExactlyInAnyOrder("id", "name", "logoUrl");
        assertThat(keys(history.get(0))).containsExactlyInAnyOrder("type", "at", "amount");
        for (int i = 1; i < history.size(); i++) {
            assertThat(keys(history.get(i))).containsExactlyInAnyOrder("type", "seq", "team", "amount", "at");
            assertThat(keys(history.get(i).get("team"))).containsExactlyInAnyOrder("id", "name");
        }

        // AC-8: valid token -> same body; invalid bearer -> 401 even for an unknown auction
        String viewerToken = token(USER_SEQ.getAndIncrement(), "VIEWER", 900);
        for (String t : List.of(viewerToken, f.auctioneerToken())) {
            HttpResponse<String> withToken = get(base + p, t);
            assertThat(withToken.statusCode()).isEqualTo(200);
            assertThat(jsonMapper.readTree(withToken.body())).isEqualTo(pCard);
        }
        assertError(get(base + p, "abc.def.ghi"), 401, "UNAUTHENTICATED");
        assertError(get("/api/v1/auctions/Zz9Yy8Xx7Ww6/results/players/abc", "abc.def.ghi"), 401, "UNAUTHENTICATED");

        // AC-2: never sold -> UNSOLD with empty history, opening price = minBid (no base price)
        JsonNode qCard = jsonMapper.readTree(get(base + q, null).body());
        assertThat(qCard.get("playerId").asLong()).isEqualTo(q);
        assertThat(qCard.get("result").asString()).isEqualTo("UNSOLD");
        assertThat(qCard.get("history")).isEmpty();
        assertThat(qCard.get("bidCount").asInt()).isZero();
        assertThat(qCard.get("soldPrice").isNull()).isTrue();
        assertThat(qCard.get("soldTeam").isNull()).isTrue();
        assertThat(qCard.get("openingPrice").asLong()).isEqualTo(1_000L);
        assertThat(qCard.get("photoUrl").asString())
                .isEqualTo("/api/v1/auctions/" + f.publicId() + "/players/" + q + "/photo");
        assertThat(qCard.has("phone")).isFalse();
        assertThat(keys(qCard)).containsExactlyInAnyOrder(CARD_KEYS);
        assertThat(qCard.get("basePrice").isNull()).isTrue();

        // AC-3: sold after an unsold lot -> only the selling lot: one LOT_OPENED and one BID
        JsonNode rCard = jsonMapper.readTree(get(base + r, f.auctioneerToken()).body());
        assertThat(rCard.get("result").asString()).isEqualTo("SOLD");
        assertThat(rCard.get("bidCount").asInt()).isEqualTo(1);
        assertThat(rCard.get("soldPrice").asLong()).isEqualTo(1_000L);
        assertThat(rCard.get("soldTeam").get("id").asLong()).isEqualTo(f.team1Id());
        assertThat(rCard.get("history")).hasSize(2);
        assertThat(rCard.get("history").get(0).get("type").asString()).isEqualTo("LOT_OPENED");
        assertThat(rCard.get("history").get(1).get("type").asString()).isEqualTo("BID");
        assertThat(rCard.get("history").get(1).get("seq").asInt()).isEqualTo(1);
        assertThat(rCard.has("phone")).isFalse();

        // AC-6: not found
        assertError(get("/api/v1/auctions/Zz9Yy8Xx7Ww6/results/players/" + p, null), 404, "AUCTION_NOT_FOUND");
        assertError(get("/api/v1/auctions/1/results/players/" + p, null), 404, "AUCTION_NOT_FOUND");
        for (String pid : List.of("99999", "abc", "0", "-1", "1.5", "99999999999999999999")) {
            assertError(get(base + pid, null), 404, "PLAYER_NOT_FOUND");
        }

        // AC-4 (base price) in a second auction; P of the first auction is not found there (AC-6)
        Fixture g = liveFixture("Card Base Cup", 2_000L);
        JsonNode lot = putUp(g);
        long s = lot.get("player").get("id").asLong();
        bid(g, g.owner1Token(), lot.get("lotId").asString(), 0, 2_000L);
        sold(g, lot.get("lotId").asString(), 1);
        assertThat(send("POST", "/api/v1/auctions/" + g.publicId() + "/complete", g.auctioneerToken(), null)
                .statusCode()).isEqualTo(200);
        String gBase = "/api/v1/auctions/" + g.publicId() + "/results/players/";
        JsonNode sCard = jsonMapper.readTree(get(gBase + s, null).body());
        assertThat(sCard.get("basePrice").asLong()).isEqualTo(2_000L);
        assertThat(sCard.get("openingPrice").asLong()).isEqualTo(2_000L);
        assertThat(sCard.get("soldPrice").asLong()).isEqualTo(2_000L);
        assertThat(sCard.get("bidCount").asInt()).isEqualTo(1);
        assertThat(sCard.get("history")).hasSize(2);
        assertThat(sCard.get("history").get(0).get("amount").asLong()).isEqualTo(2_000L);
        assertThat(sCard.get("history").get(1).get("amount").asLong()).isEqualTo(2_000L);
        assertError(get(gBase + p, null), 404, "PLAYER_NOT_FOUND");

        // UNSOLD player with a base price opens at that base price
        long unsoldWithBase = g.playerIds().stream().filter(id -> id != s).findFirst().orElseThrow();
        JsonNode baseCard = jsonMapper.readTree(get(gBase + unsoldWithBase, null).body());
        assertThat(baseCard.get("result").asString()).isEqualTo("UNSOLD");
        assertThat(baseCard.get("openingPrice").asLong()).isEqualTo(2_000L);

        // A SOLD row without a saved lot cannot be shown: 500, not a made-up card
        markSoldWithoutLot(unsoldWithBase, g.team2Id());
        assertError(get(gBase + unsoldWithBase, null), 500, "INTERNAL_ERROR");
    }

    private static final String[] CARD_KEYS = {
        "playerId", "firstName", "lastName", "role", "photoUrl", "basePrice",
        "openingPrice", "result", "soldPrice", "soldTeam", "bidCount", "history"
    };

    private static List<String> keys(JsonNode node) {
        return new ArrayList<>(node.propertyNames());
    }

    // ---- live flow helpers ----

    private JsonNode putUp(Fixture f) throws Exception {
        HttpResponse<String> up = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots",
                f.auctioneerToken(), null);
        assertThat(up.statusCode()).as(up.body()).isEqualTo(201);
        return jsonMapper.readTree(up.body()).get("lot");
    }

    private void bid(Fixture f, String ownerToken, String lotId, long version, long amount) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/bids",
                ownerToken, "{\"lotId\":\"" + lotId + "\",\"version\":" + version + ",\"amount\":" + amount + "}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
    }

    private void sold(Fixture f, String lotId, long version) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/sold",
                f.auctioneerToken(), "{\"lotId\":\"" + lotId + "\",\"version\":" + version + "}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
    }

    private void unsold(Fixture f, String lotId) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + f.publicId() + "/lots/current/unsold",
                f.auctioneerToken(), "{\"lotId\":\"" + lotId + "\",\"version\":0}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
    }

    // ---- fixture helpers ----

    private Fixture liveFixture(String name, Long basePrice) throws Exception {
        String auctioneerToken = token(USER_SEQ.getAndIncrement(), "AUCTIONEER", 900);
        String publicId = createAuction(auctioneerToken, name);
        long auctionId = auctionDirectory.find(publicId).id();
        long owner1 = registeredUser();
        long owner2 = registeredUser();
        long team1 = insertAcceptedTeam(auctionId, "Hyderabad Hawks", owner1);
        long team2 = insertAcceptedTeam(auctionId, "Mumbai Kings", owner2);
        List<Long> players = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            players.add(insertPlayer(auctionId, "Card" + i, basePrice));
        }
        HttpResponse<String> start = send("POST", "/api/v1/auctions/" + publicId + "/start", auctioneerToken, null);
        assertThat(start.statusCode()).as(start.body()).isEqualTo(200);
        return new Fixture(publicId, auctionId, auctioneerToken,
                token(owner1, "AUCTIONEER", 900), team1, token(owner2, "AUCTIONEER", 900), team2,
                List.copyOf(players));
    }

    private String createAuction(String token, String name) throws Exception {
        Instant startAt = Instant.now().plusSeconds(3_600);
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token, """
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

    private long insertPlayer(long auctionId, String firstName, Long basePrice) {
        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO player_player(auction_id, first_name, last_name, role, phone, base_price, "
                        + "created_at, updated_at) VALUES (:a, :fn, 'Test', 'BATSMAN', :phone, :bp, :now, :now)")
                .param("a", auctionId)
                .param("fn", firstName)
                .param("phone", String.valueOf(PLAYER_PHONE_SEQ.getAndIncrement()))
                .param("bp", basePrice)
                .param("now", now)
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    private void setPhoto(long playerId) {
        jdbc.sql("UPDATE player_player SET photo_key = :key, photo_content_type = 'image/jpeg' WHERE id = :id")
                .param("key", "players/card-test-" + playerId + ".jpg")
                .param("id", playerId)
                .update();
    }

    private void markSoldWithoutLot(long playerId, long teamId) {
        Instant now = Instant.now();
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = 2000, sold_team_id = :teamId, "
                        + "sold_at = :soldAt, version = version + 1, updated_at = :soldAt WHERE id = :id")
                .param("teamId", teamId)
                .param("soldAt", Timestamp.from(now))
                .param("id", playerId)
                .update();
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

    private long registeredUser() {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "VALUES (:phone, 'Owner', 'User', :now, :now)")
                .param("phone", "+91" + PHONE_SEQ.getAndIncrement())
                .param("now", Timestamp.from(Instant.now()))
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    // ---- HTTP helpers ----

    private void assertError(HttpResponse<String> res, int status, String errorCode) throws Exception {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(status);
        assertThat(jsonMapper.readTree(res.body()).get("errorCode").asString()).isEqualTo(errorCode);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return send("GET", path, token, null);
    }

    private HttpResponse<String> send(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", "req-card-test");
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
