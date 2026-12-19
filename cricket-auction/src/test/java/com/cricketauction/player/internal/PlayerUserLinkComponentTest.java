package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auth.UserRegistered;
import com.cricketauction.common.security.JwtProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Developer component test for FEAT-021 and FEAT-032 on real PostgreSQL: players linked to registered users on add
 * and edit, on a later registration in auctions of every status (synchronously, before the verify response), sale
 * data untouched by linking, the PLAYER role in the auction list with mixed roles, view-only access for a linked
 * player, no link details in player responses, and the {@code player.linked} final_log event without the phone.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PlayerUserLinkComponentTest {

    private static final Path OUTBOX = createOutbox();
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9772100001L);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.fake.outbox-file", () -> OUTBOX.toString());
    }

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
    PlayerUserLinker linker;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void linksOnAddEditAndLaterRegistrationAndListsThePlayerRole(CapturedOutput output) throws Exception {
        User a = createUser("Arjun");
        User p = createUser("Priya");
        User o1 = createUser("Ravi");
        String uPhone = nextPhone();
        String tokenA = token(a.id());
        String tokenP = token(p.id());
        String tokenO1 = token(o1.id());
        String a1 = createAuction(tokenA, "Link Cup A");

        // AC-1: linked on add; the list item carries PLAYER only
        JsonNode virat = json(send("POST", players(a1), tokenA, "req-l-add",
                "{\"firstName\":\"Virat\",\"role\":\"BATSMAN\",\"phone\":\"" + p.phone() + "\"}"), 201);
        long viratId = virat.get("id").asLong();
        JsonNode pItem = item(tokenP, "", a1);
        assertThat(roles(pItem)).containsExactly("PLAYER");
        assertThat(pItem.get("myTeam").isNull()).isTrue();
        assertThat(pItem.get("canManage").asBoolean()).isFalse();

        // AC-8: the player object has the same keys as an unlinked one
        JsonNode unlinked = json(send("POST", players(a1), tokenA, "req-l-nophone",
                "{\"firstName\":\"Nobody\",\"role\":\"BOWLER\"}"), 201);
        assertThat(fieldNames(virat)).isEqualTo(fieldNames(unlinked)).doesNotContain("userId", "linked");

        // AC-3: phones that are not Indian mobiles, or no phone, never link
        json(send("POST", players(a1), tokenA, "req-l-short",
                "{\"firstName\":\"Shorty\",\"role\":\"BOWLER\",\"phone\":\"98765\"}"), 201);
        json(send("POST", players(a1), tokenA, "req-l-zero",
                "{\"firstName\":\"Zero\",\"role\":\"BOWLER\",\"phone\":\"0876500011\"}"), 201);
        assertThat(jdbc.sql("SELECT count(*) FROM player_player p JOIN auction_auction a ON a.id = p.auction_id "
                        + "WHERE a.public_id = :id AND p.user_id IS NOT NULL")
                .param("id", a1).query(Long.class).single()).isEqualTo(1L);

        // AC-2: an unregistered number links when that user registers, before the verify response returns
        json(send("POST", players(a1), tokenA, "req-l-rahul",
                "{\"firstName\":\"Rahul\",\"role\":\"BOWLER\",\"phone\":\"" + uPhone + "\"}"), 201);
        String tokenU = registerAndVerify("Usha", uPhone, "req-l-verify");
        assertThat(roles(item(tokenU, "", a1))).containsExactly("PLAYER");

        // BR-8: final_log of the verify request has player.linked with the count and no raw phone
        List<String> verifyLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"") && l.contains("\"requestId\":\"req-l-verify\""))
                .toList();
        assertThat(verifyLogs).singleElement().satisfies(l -> assertThat(l)
                .contains("\"name\":\"player.linked\"")
                .contains("count=1")
                .doesNotContain(uPhone));

        // AC-7: the linked player only views
        long viratVersion = virat.get("version").asLong();
        assertThat(send("PUT", players(a1) + "/" + viratId, tokenP, "req-l-p-put",
                "{\"firstName\":\"Me\",\"role\":\"BATSMAN\",\"version\":" + viratVersion + "}").statusCode())
                .isEqualTo(403);
        assertThat(send("DELETE", players(a1) + "/" + viratId, tokenP, "req-l-p-del", null).body())
                .contains("\"errorCode\":\"NOT_AUCTION_OWNER\"");
        JsonNode asP = json(send("GET", players(a1) + "/" + viratId, tokenP, "req-l-p-get", null), 200);
        assertThat(asP.has("phone")).isFalse();

        // AC-4: edit re-links and unlinks (first to a number nobody has registered)
        viratVersion = edit(tokenA, a1, viratId, nextPhone(), viratVersion);
        assertThat(item(tokenP, "", a1)).isNull();
        viratVersion = edit(tokenA, a1, viratId, p.phone(), viratVersion);
        assertThat(roles(item(tokenP, "", a1))).containsExactly("PLAYER");
        viratVersion = edit(tokenA, a1, viratId, null, viratVersion);
        assertThat(item(tokenP, "", a1)).isNull();
        edit(tokenA, a1, viratId, p.phone(), viratVersion);
        assertThat(send("DELETE", players(a1) + "/" + viratId, tokenA, "req-l-del", null).statusCode())
                .isEqualTo(204);
        assertThat(item(tokenP, "", a1)).isNull();

        // AC-6: mixed roles, one item per auction, roles in AUCTIONEER, TEAM_OWNER, PLAYER order
        JsonNode team = json(send("POST", "/api/v1/auctions/" + a1 + "/teams", tokenA, "req-l-team",
                "{\"name\":\"Link Hawks\",\"ownerPhone\":\"" + o1.phone() + "\"}"), 201);
        json(send("POST", players(a1), tokenA, "req-l-o1",
                "{\"firstName\":\"Ravi\",\"role\":\"BATSMAN\",\"phone\":\"" + o1.phone() + "\"}"), 201);
        JsonNode o1Item = item(tokenO1, "", a1);
        assertThat(roles(o1Item)).containsExactly("TEAM_OWNER", "PLAYER");
        assertThat(o1Item.get("myTeam").get("id").asLong()).isEqualTo(team.get("id").asLong());
        assertThat(list(tokenO1, "").stream().filter(i -> a1.equals(i.get("id").asText()))).hasSize(1);

        json(send("POST", players(a1), tokenA, "req-l-self",
                "{\"firstName\":\"Arjun\",\"role\":\"BATSMAN\",\"phone\":\"" + a.phone() + "\"}"), 201);
        JsonNode aItem = item(tokenA, "", a1);
        assertThat(roles(aItem)).containsExactly("AUCTIONEER", "PLAYER");
        assertThat(aItem.get("canManage").asBoolean()).isTrue();

        // AC-5 and AC-9: P is a player in B's auction and auctioneer of own p1
        User b = createUser("Bala");
        String b1 = createAuction(token(b.id()), "Link Cup B");
        json(send("POST", players(b1), token(b.id()), "req-l-b1",
                "{\"firstName\":\"Priya\",\"role\":\"BOWLER\",\"phone\":\"" + p.phone() + "\"}"), 201);
        String p1 = createAuction(tokenP, "Priya Own Cup");
        assertThat(ids(list(tokenP, "?role=PLAYER"))).containsExactly(b1);
        assertThat(ids(list(tokenP, "?role=AUCTIONEER"))).containsExactly(p1);
        assertThat(ids(list(tokenP, ""))).containsExactlyInAnyOrder(b1, p1);
    }

    @Test
    void laterRegistrationLinksCompletedAuctionsKeepsSaleDataAndASecondDeliveryChangesNothing() throws Exception {
        User a = createUser("Kiran");
        String tokenA = token(a.id());
        String phone = nextPhone();
        String draft = createAuction(tokenA, "Open Cup");
        String done = createAuction(tokenA, "Done Cup");
        json(send("POST", players(draft), tokenA, "req-c-1",
                "{\"firstName\":\"Open\",\"role\":\"BATSMAN\",\"phone\":\"" + phone + "\"}"), 201);
        long soldPlayer = json(send("POST", players(done), tokenA, "req-c-2",
                "{\"firstName\":\"Done\",\"role\":\"BATSMAN\",\"phone\":\"" + phone + "\"}"), 201)
                .get("id").asLong();
        jdbc.sql("UPDATE auction_auction SET status = 'COMPLETED', started_at = now(), completed_at = now() "
                        + "WHERE public_id = :id")
                .param("id", done)
                .update();
        // FEAT-032 AC-3: the player in the COMPLETED auction was SOLD before the user registered
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = 5000, sold_team_id = 424242, "
                        + "sold_at = now() WHERE id = :id")
                .param("id", soldPlayer)
                .update();
        Sale before = sale(soldPlayer);

        String tokenU = registerAndVerify("Late", phone, "req-c-verify");

        // FEAT-032 AC-1, AC-2: the COMPLETED auction is linked as well as the DRAFT one
        assertThat(ids(list(tokenU, ""))).containsExactlyInAnyOrder(draft, done);
        assertThat(roles(item(tokenU, "", done))).containsExactly("PLAYER");
        assertThat(jdbc.sql("SELECT count(*) FROM player_player WHERE phone = :p AND user_id IS NULL")
                .param("p", phone).query(Long.class).single()).isZero();
        // FEAT-032 AC-3, BR-2: sold team, price, time, status and version are unchanged
        assertThat(sale(soldPlayer)).isEqualTo(before);

        // The same UserRegistered delivered a second time changes nothing
        long userId = jdbc.sql("SELECT id FROM auth_user WHERE phone_e164 = :p")
                .param("p", "+91" + phone).query(Long.class).single();
        linker.onUserRegistered(new UserRegistered(userId, "+91" + phone));
        assertThat(ids(list(tokenU, ""))).containsExactlyInAnyOrder(draft, done);
        assertThat(jdbc.sql("SELECT count(*) FROM player_player WHERE phone = :p AND user_id = :u")
                .param("p", phone).param("u", userId).query(Long.class).single()).isEqualTo(2L);
        assertThat(sale(soldPlayer)).isEqualTo(before);
    }

    private Sale sale(long playerId) {
        return jdbc.sql("SELECT status, sold_price, sold_team_id, sold_at, version FROM player_player WHERE id = :id")
                .param("id", playerId)
                .query((rs, n) -> new Sale(rs.getString("status"), rs.getLong("sold_price"),
                        rs.getLong("sold_team_id"), rs.getTimestamp("sold_at").toInstant(), rs.getLong("version")))
                .single();
    }

    private long edit(String token, String auctionId, long playerId, String phone, long version) throws Exception {
        String phoneJson = phone == null ? "" : ",\"phone\":\"" + phone + "\"";
        JsonNode saved = json(send("PUT", players(auctionId) + "/" + playerId, token, "req-l-edit",
                "{\"firstName\":\"Virat\",\"role\":\"BATSMAN\"" + phoneJson + ",\"version\":" + version + "}"), 200);
        return saved.get("version").asLong();
    }

    private JsonNode item(String token, String query, String auctionId) throws Exception {
        return list(token, query).stream().filter(i -> auctionId.equals(i.get("id").asText()))
                .findFirst().orElse(null);
    }

    private List<JsonNode> list(String token, String query) throws Exception {
        JsonNode page = json(send("GET", "/api/v1/auctions" + query, token, "req-l-list", null), 200);
        List<JsonNode> items = new ArrayList<>();
        page.get("items").forEach(items::add);
        return items;
    }

    private static List<String> ids(List<JsonNode> items) {
        return items.stream().map(i -> i.get("id").asText()).toList();
    }

    private static List<String> roles(JsonNode item) {
        assertThat(item).as("auction list item").isNotNull();
        List<String> roles = new ArrayList<>();
        item.get("myRoles").forEach(r -> roles.add(r.asText()));
        return roles;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>(node.propertyNames());
        names.sort(String::compareTo);
        return names;
    }

    private JsonNode json(HttpResponse<String> res, int expectedStatus) {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(expectedStatus);
        return jsonMapper.readTree(res.body());
    }

    private static String players(String auctionId) {
        return "/api/v1/auctions/" + auctionId + "/players";
    }

    private String registerAndVerify(String firstName, String phone, String requestId) throws Exception {
        JsonNode challenge = json(send("POST", "/api/v1/auth/register", null, requestId + "-req",
                "{\"firstName\":\"" + firstName + "\",\"phone\":\"" + phone + "\"}"), 202);
        JsonNode session = json(send("POST", "/api/v1/auth/register/verify", null, requestId,
                "{\"challengeId\":\"" + challenge.get("challengeId").asText() + "\",\"code\":\""
                        + lastOutboxCode(phone) + "\"}"), 201);
        return session.get("accessToken").asText();
    }

    private String lastOutboxCode(String phone) throws IOException {
        List<String> lines = Files.readAllLines(OUTBOX, StandardCharsets.UTF_8).stream()
                .filter(l -> l.contains("\"phone\":\"" + phone + "\"")).toList();
        assertThat(lines).isNotEmpty();
        return jsonMapper.readTree(lines.getLast()).get("code").asText();
    }

    private String createAuction(String token, String name) throws Exception {
        String start = Instant.now().plusSeconds(86_400).toString();
        JsonNode auction = json(send("POST", "/api/v1/auctions", token, "req-l-auction", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(name, start)), 201);
        return auction.get("id").asText();
    }

    private HttpResponse<String> send(String method, String path, String bearerToken, String requestId, String json)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId);
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (json != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String token(long userId) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("roles", List.of("AUCTIONEER"))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private User createUser(String firstName) {
        String localPhone = nextPhone();
        Instant now = Instant.now();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "VALUES (:phone, :first, NULL, :now, :now)")
                .param("phone", "+91" + localPhone)
                .param("first", firstName)
                .param("now", Timestamp.from(now))
                .update(keys, "id");
        return new User(keys.getKeyAs(Long.class), localPhone);
    }

    private static String nextPhone() {
        return String.valueOf(PHONE_SEQ.getAndIncrement());
    }

    private static Path createOutbox() {
        try {
            Path file = Files.createTempFile("player-link-component-outbox-", ".jsonl");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record User(long id, String phone) {
    }

    private record Sale(String status, long soldPrice, long soldTeamId, Instant soldAt, long version) {
    }
}
