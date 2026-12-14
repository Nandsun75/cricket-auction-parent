package com.cricketauction.player.internal;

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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;

/**
 * Developer component test for FEAT-004 AC-20 (player cap under concurrency) and LIVE cap enforcement.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.auction.max-players=5")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PlayerCapConcurrencyComponentTest {

    private static final Pattern STRING_ID = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");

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
    void enforcesPlayerCapUnderConcurrencyInDraftAndLive() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            for (int round = 0; round < 3; round++) {
                String tokenA = token(8101L + round);
                String auctionId = createAuction(tokenA, "Cap Cup " + round);
                for (int i = 0; i < 3; i++) {
                    assertThat(addPlayer(auctionId, tokenA, "Init" + i).statusCode()).isEqualTo(201);
                }

                CountDownLatch ready = new CountDownLatch(5);
                CountDownLatch go = new CountDownLatch(1);
                List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    final int idx = i;
                    tasks.add(() -> {
                        ready.countDown();
                        go.await();
                        return addPlayer(auctionId, tokenA, "Race" + idx);
                    });
                }
                List<Future<HttpResponse<String>>> futures = new ArrayList<>();
                for (Callable<HttpResponse<String>> t : tasks) {
                    futures.add(pool.submit(t));
                }
                ready.await();
                go.countDown();

                int created = 0;
                int capped = 0;
                for (Future<HttpResponse<String>> f : futures) {
                    HttpResponse<String> r = f.get();
                    if (r.statusCode() == 201) {
                        created++;
                    } else if (r.statusCode() == 409) {
                        assertThat(r.body())
                                .contains("\"errorCode\":\"PLAYER_LIMIT_REACHED\"")
                                .contains("\"currentPlayers\":5")
                                .contains("\"maxPlayers\":5");
                        capped++;
                    }
                }
                assertThat(created).isEqualTo(2);
                assertThat(capped).isEqualTo(3);

                // LIVE auction enforces the exact same cap
                jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :now WHERE public_id = :pid")
                        .param("now", Timestamp.from(Instant.now())).param("pid", auctionId).update();
                HttpResponse<String> liveOverCap = addPlayer(auctionId, tokenA, "LiveExtra");
                assertThat(liveOverCap.statusCode()).isEqualTo(409);
                assertThat(liveOverCap.body()).contains("\"errorCode\":\"PLAYER_LIMIT_REACHED\"");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private String createAuction(String token, String name) throws Exception {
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
                """.formatted(name, Instant.now().plusSeconds(86_400)));
        assertThat(res.statusCode()).isEqualTo(201);
        Matcher m = STRING_ID.matcher(res.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private HttpResponse<String> addPlayer(String auctionId, String token, String firstName) throws Exception {
        return send("POST", "/api/v1/auctions/" + auctionId + "/players", token, """
                {"firstName":"%s","role":"BATSMAN"}""".formatted(firstName));
    }

    private HttpResponse<String> send(String method, String path, String token, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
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
}
