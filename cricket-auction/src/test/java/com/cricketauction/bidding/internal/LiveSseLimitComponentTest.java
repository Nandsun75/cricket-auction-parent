package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.common.security.JwtProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies per-instance SSE connection limit enforcement and slot cleanup on client disconnect.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.bidding.sse.max-connections-per-instance=2",
        "app.bidding.sse.max-connections-per-auction=10",
        "app.bidding.sse.heartbeat-interval=200ms"
})
class LiveSseLimitComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_400_000L);

    @LocalServerPort
    int port;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    JsonMapper jsonMapper;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void enforcesPerInstanceConnectionLimitAcrossAuctionsAndFreesSlotOnDisconnect() throws Exception {
        String auctionA = createDraftAuction("Limit A");
        String auctionB = createDraftAuction("Limit B");
        String auctionC = createDraftAuction("Limit C");

        try (SseTestClient c1 = SseTestClient.connect(http, port,
                     "/api/v1/auctions/" + auctionA + "/live", "req-lim-1");
             SseTestClient c2 = SseTestClient.connect(http, port,
                     "/api/v1/auctions/" + auctionB + "/live", "req-lim-2")) {
            assertThat(c1.statusCode()).isEqualTo(200);
            assertThat(c2.statusCode()).isEqualTo(200);
            assertThat(c1.nextEvent(5, TimeUnit.SECONDS).event()).isEqualTo("snapshot");
            assertThat(c2.nextEvent(5, TimeUnit.SECONDS).event()).isEqualTo("snapshot");

            HttpResponse<String> rejected = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port
                                    + "/api/v1/auctions/" + auctionC + "/live"))
                            .header("Accept", "text/event-stream")
                            .header("X-Request-Id", "req-lim-503")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(rejected.statusCode()).isEqualTo(503);
            assertThat(rejected.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
            assertThat(jsonMapper.readTree(rejected.body()).get("errorCode").asString())
                    .isEqualTo("LIVE_CONNECTIONS_FULL");

            c1.close();

            Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> {
                try (SseTestClient c3 = SseTestClient.connect(http, port,
                        "/api/v1/auctions/" + auctionC + "/live", "req-lim-3")) {
                    assertThat(c3.statusCode()).isEqualTo(200);
                    assertThat(c3.nextEvent(5, TimeUnit.SECONDS).event()).isEqualTo("snapshot");
                }
            });
        }
    }

    private String createDraftAuction(String name) throws Exception {
        Instant now = Instant.now();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder()
                        .issuer(jwtProperties.issuer())
                        .subject(String.valueOf(USER_SEQ.getAndIncrement()))
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(900))
                        .claim("roles", List.of("AUCTIONEER"))
                        .build())).getTokenValue();
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auctions"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("""
                                {
                                  "name": "%s",
                                  "scheduledStartAt": "%s",
                                  "budgetPerTeam": 15000,
                                  "minPlayersPerTeam": 3,
                                  "maxPlayersPerTeam": 4,
                                  "minBid": 1000,
                                  "bidIncrement": 500
                                }
                                """.formatted(name, now.plusSeconds(3_600))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(201);
        return jsonMapper.readTree(res.body()).get("id").asString();
    }
}
