package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.common.security.JwtProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

/**
 * Verifies {@code app.auction.max-teams} enforcement under sequential and concurrent adds (FEAT-003 AC-15, AC-16, AC-20).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.auction.max-teams=3")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class TeamCapComponentTest {

    private static final Pattern AUCTION_ID_FIELD = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9210000001L);

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void concurrentAddsNeverExceedConfiguredMaxTeamsCap() throws Exception {
        long auctioneerId = createUser("Cap", "Boss").id();
        String tokenA = token(auctioneerId);
        String auctionId = createAuction(tokenA, "Cap Cup");

        // Add 2 teams first, leaving 1 slot under cap=3
        for (int i = 1; i <= 2; i++) {
            UserFixture u = createUser("Init", "User" + i);
            HttpResponse<String> res = send("POST", "/api/v1/auctions/" + auctionId + "/teams", tokenA,
                    "{\"name\":\"Init Team " + i + "\",\"ownerPhone\":\"" + u.localPhone() + "\"}");
            assertThat(res.statusCode()).isEqualTo(201);
        }

        // Send 5 concurrent adds with distinct names and owners -> exactly 1 succeeds (201) and 4 get TEAM_LIMIT_REACHED
        List<UserFixture> contenders = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            contenders.add(createUser("Race", "User" + i));
        }
        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return send("POST", "/api/v1/auctions/" + auctionId + "/teams", tokenA,
                            "{\"name\":\"Race Team " + idx + "\",\"ownerPhone\":\""
                                    + contenders.get(idx).localPhone() + "\"}");
                }));
            }
            ready.await();
            go.countDown();
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (Future<HttpResponse<String>> f : futures) {
                responses.add(f.get());
            }
            assertThat(responses.stream().filter(r -> r.statusCode() == 201).count()).isEqualTo(1);
            List<HttpResponse<String>> rejected = responses.stream().filter(r -> r.statusCode() == 409).toList();
            assertThat(rejected).hasSize(4);
            assertThat(rejected).allSatisfy(r -> assertThat(r.body())
                    .contains("\"errorCode\":\"TEAM_LIMIT_REACHED\"")
                    .contains("\"currentTeams\":3")
                    .contains("\"maxTeams\":3"));
        } finally {
            pool.shutdownNow();
        }
    }

    private UserFixture createUser(String firstName, String lastName) {
        String local = String.valueOf(PHONE_SEQ.getAndIncrement());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                + "VALUES (:phone, :first, :last, :now, :now)")
                .param("phone", "+91" + local)
                .param("first", firstName)
                .param("last", lastName)
                .param("now", Timestamp.from(Instant.now()))
                .update(keys, "id");
        return new UserFixture(keys.getKeyAs(Long.class), local);
    }

    private String createAuction(String token, String name) throws Exception {
        String start = Instant.now().plusSeconds(86_400).toString();
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token, """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(name, start));
        assertThat(res.statusCode()).isEqualTo(201);
        Matcher m = AUCTION_ID_FIELD.matcher(res.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private HttpResponse<String> send(String method, String path, String bearerToken, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json));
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

    private record UserFixture(long id, String localPhone) {
    }
}
