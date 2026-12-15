package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionCompleted;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.web.ApiException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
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

/**
 * Developer component test for FEAT-010 on real PostgreSQL with real team and player modules:
 * transitions only AVAILABLE players (leaving already-UNSOLD and SOLD untouched), logs exact unsold=N,
 * publishes {@link AuctionCompleted} after commit, enforces {@code BIDDING_IN_PROGRESS}, enforces
 * {@link ChangeScope#LOTS} -> {@code AUCTION_NOT_LIVE} and COMPLETED locks, and serializes concurrent
 * Completes and player edits.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, CompleteAuctionComponentTest.EventConfig.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class CompleteAuctionComponentTest {

    private static final Pattern ID_FIELD = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");
    private static final AtomicLong AUCTIONEER_SEQ = new AtomicLong(8_400_001L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9885500001L);
    private static final int RACE_RUNS = 20;

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    AuctionRepository repository;

    @Autowired
    AuctionGuard guard;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    CompletedRecorder completed;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void clearEvents() {
        completed.events.clear();
    }

    @Test
    void completeTransitionsOnlyAvailablePlayersLogsExactUnsoldAndPublishesAfterCommit(CapturedOutput output)
            throws Exception {
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        String publicId = startedAuction(token, "Complete Cup");
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        long teamId = jdbc.sql("SELECT min(id) FROM team_team WHERE auction_id = :a")
                .param("a", auctionId).query(Long.class).single();

        // Start created 4 AVAILABLE players; turn P3 into already-UNSOLD (v=3) and P4 into SOLD (v=4)
        List<Long> playerIds = jdbc.sql("SELECT id FROM player_player WHERE auction_id = :a ORDER BY id")
                .param("a", auctionId).query(Long.class).list();
        long avail1 = playerIds.get(0);
        long avail2 = playerIds.get(1);
        long prevUnsold = playerIds.get(2);
        long sold = playerIds.get(3);

        Instant priorUpdate = Instant.parse("2026-12-10T08:00:00Z");
        jdbc.sql("UPDATE player_player SET status = 'UNSOLD', version = 3, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(priorUpdate)).param("id", prevUnsold).update();
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = 5000, sold_team_id = :team, "
                        + "sold_at = :ts, version = 4, updated_at = :ts WHERE id = :id")
                .param("team", teamId).param("ts", Timestamp.from(priorUpdate)).param("id", sold).update();

        // Body and Content-Type are ignored (AC-7)
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + publicId + "/complete",
                token, "req-comp-ok", "{\"status\":\"DRAFT\"}");

        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(res.body()).contains("\"status\":\"COMPLETED\"", "\"version\":2", "\"canManage\":true");
        assertThat(res.body()).doesNotContain("startReadiness", "actionItems", "startedEarly", "delayed", "serverTime");

        AuctionRow row = repository.findById(auctionId).orElseThrow();
        assertThat(row.status()).isEqualTo(AuctionStatus.COMPLETED);
        assertThat(row.completedAt()).isNotNull();
        assertThat(row.completedAt()).isAfterOrEqualTo(row.startedAt());

        // AuctionCompleted published after commit with (auctionId, startedAt, completedAt)
        assertThat(completed.events).containsExactly(
                new AuctionCompleted(auctionId, row.startedAt(), row.completedAt()));

        // Only the 2 AVAILABLE rows transitioned (UNSOLD, version + 1, updated_at = completedAt)
        for (long id : List.of(avail1, avail2)) {
            PlayerSnapshot snap = playerSnapshot(id);
            assertThat(snap.status()).isEqualTo("UNSOLD");
            assertThat(snap.version()).isEqualTo(1L);
            assertThat(snap.updatedAt()).isEqualTo(row.completedAt());
        }

        // Already-UNSOLD and SOLD rows keep exact status, version, and updated_at
        PlayerSnapshot unsoldSnap = playerSnapshot(prevUnsold);
        assertThat(unsoldSnap.status()).isEqualTo("UNSOLD");
        assertThat(unsoldSnap.version()).isEqualTo(3L);
        assertThat(unsoldSnap.updatedAt()).isEqualTo(priorUpdate);

        PlayerSnapshot soldSnap = playerSnapshot(sold);
        assertThat(soldSnap.status()).isEqualTo("SOLD");
        assertThat(soldSnap.version()).isEqualTo(4L);
        assertThat(soldSnap.updatedAt()).isEqualTo(priorUpdate);

        // Players endpoint filters reflect all 3 UNSOLD and 0 AVAILABLE
        HttpResponse<String> unsoldList = send("GET", "/api/v1/auctions/" + publicId + "/players?status=UNSOLD",
                null, "req-comp-unsold");
        assertThat(unsoldList.statusCode()).isEqualTo(200);
        assertThat(unsoldList.body()).contains("\"id\":" + avail1, "\"id\":" + avail2, "\"id\":" + prevUnsold)
                .doesNotContain("\"id\":" + sold);

        HttpResponse<String> availList = send("GET", "/api/v1/auctions/" + publicId + "/players?status=AVAILABLE",
                null, "req-comp-avail");
        assertThat(availList.statusCode()).isEqualTo(200);
        assertThat(availList.body()).isEqualTo("[]");

        // FinalLog records auction.completed unsold=2 (only AVAILABLE transitioned, not already-UNSOLD or SOLD)
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-comp-ok")
                && l.contains("auction.lockForComplete")
                && l.contains("auction.completed")
                && l.contains("unsold=2"));

        // Second complete is refused with 409 AUCTION_NOT_COMPLETABLE and publishes no extra event
        HttpResponse<String> again = send("POST", "/api/v1/auctions/" + publicId + "/complete",
                token, "req-comp-again");
        assertError(again, 409, "AUCTION_NOT_COMPLETABLE");
        assertThat(repository.findById(auctionId).orElseThrow().version()).isEqualTo(2L);
        assertThat(completed.events).hasSize(1);
    }

    @Test
    void inBiddingPlayerBlocksCompleteAndGuardLotsReturnsAuctionNotLiveOnCompleted() throws Exception {
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        String publicId = startedAuction(token, "Bidding Block Cup");
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        long p1 = jdbc.sql("SELECT min(id) FROM player_player WHERE auction_id = :a")
                .param("a", auctionId).query(Long.class).single();

        jdbc.sql("UPDATE player_player SET status = 'IN_BIDDING' WHERE id = :id").param("id", p1).update();
        HttpResponse<String> blocked = send("POST", "/api/v1/auctions/" + publicId + "/complete",
                token, "req-comp-bidding");
        assertError(blocked, 409, "BIDDING_IN_PROGRESS");
        assertThat(repository.findById(auctionId).orElseThrow().status()).isEqualTo(AuctionStatus.LIVE);
        assertThat(completed.events).isEmpty();

        // Mark player UNSOLD and complete cleanly
        jdbc.sql("UPDATE player_player SET status = 'UNSOLD' WHERE id = :id").param("id", p1).update();
        assertThat(send("POST", "/api/v1/auctions/" + publicId + "/complete", token, "req-comp-now").statusCode())
                .isEqualTo(200);

        // AuctionGuard LOTS scope returns 409 AUCTION_NOT_LIVE on COMPLETED (BR-7)
        assertThatThrownBy(() -> tx.executeWithoutResult(
                s -> guard.lockForChange(publicId, owner, ChangeScope.LOTS)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(409);
                    assertThat(e.errorCode()).isEqualTo("AUCTION_NOT_LIVE");
                });

        // Owner's LIVE slot is now free: second ready DRAFT auction can start immediately (AC-14)
        String next = readyAuction(token, "Next Cup");
        assertThat(send("POST", "/api/v1/auctions/" + next + "/start", token, "req-start-next").statusCode())
                .isEqualTo(200);
    }

    @Test
    void concurrentDoubleCompleteAndCompleteRacingPlayerEditSerializeCleanly() throws Exception {
        for (int run = 0; run < 10; run++) {
            String token = token(AUCTIONEER_SEQ.getAndIncrement());
            String auction = startedAuction(token, "Double Complete " + run);

            List<HttpResponse<String>> results = race(
                    () -> send("POST", "/api/v1/auctions/" + auction + "/complete", token, "dc-1"),
                    () -> send("POST", "/api/v1/auctions/" + auction + "/complete", token, "dc-2"));

            assertThat(results.stream().map(HttpResponse::statusCode).sorted().toList()).containsExactly(200, 409);
            assertThat(results).anyMatch(r -> r.body().contains("\"errorCode\":\"AUCTION_NOT_COMPLETABLE\""));
        }

        for (int run = 0; run < RACE_RUNS; run++) {
            String token = token(AUCTIONEER_SEQ.getAndIncrement());
            String auction = startedAuction(token, "Edit Race " + run);
            long auctionId = repository.findByPublicId(auction).orElseThrow().id();
            long playerId = jdbc.sql("SELECT min(id) FROM player_player WHERE auction_id = :a")
                    .param("a", auctionId).query(Long.class).single();

            List<HttpResponse<String>> results = race(
                    () -> send("POST", "/api/v1/auctions/" + auction + "/complete", token, "er-comp"),
                    () -> send("PUT", "/api/v1/auctions/" + auction + "/players/" + playerId, token, "er-put",
                            "{\"firstName\":\"Updated\",\"role\":\"BATSMAN\",\"version\":0}"));

            HttpResponse<String> comp = results.get(0);
            HttpResponse<String> edit = results.get(1);
            assertThat(comp.statusCode()).as(comp.body()).isEqualTo(200);

            PlayerSnapshot snap = playerSnapshot(playerId);
            assertThat(snap.status()).isEqualTo("UNSOLD");
            if (edit.statusCode() == 200) {
                assertThat(snap.firstName()).isEqualTo("Updated");
                assertThat(snap.version()).isEqualTo(2L);
            } else {
                assertError(edit, 409, "AUCTION_LOCKED");
                assertThat(snap.firstName()).isEqualTo("Player1");
                assertThat(snap.version()).isEqualTo(1L);
            }
        }
    }

    private record PlayerSnapshot(String firstName, String status, long version, Instant updatedAt) {
    }

    private PlayerSnapshot playerSnapshot(long playerId) {
        return jdbc.sql("SELECT first_name, status, version, updated_at FROM player_player WHERE id = :id")
                .param("id", playerId)
                .query((rs, n) -> new PlayerSnapshot(
                        rs.getString("first_name"),
                        rs.getString("status"),
                        rs.getLong("version"),
                        rs.getTimestamp("updated_at").toInstant().truncatedTo(ChronoUnit.MICROS)))
                .single();
    }

    private String readyAuction(String token, String name) throws Exception {
        String publicId = createAuction(token, name, Instant.now().plusSeconds(86_400));
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        insertTeam(auctionId, "Team 1", registeredUser());
        insertTeam(auctionId, "Team 2", registeredUser());
        addPlayers(auctionId, 4);
        return publicId;
    }

    private String startedAuction(String token, String name) throws Exception {
        String publicId = readyAuction(token, name);
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + publicId + "/start", token, "req-setup");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        return publicId;
    }

    private void insertTeam(long auctionId, String name, long ownerUserId) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                        + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                .param("a", auctionId).param("name", name).param("owner", ownerUserId).param("now", now)
                .update();
    }

    private void addPlayers(long auctionId, int count) {
        Timestamp now = Timestamp.from(Instant.now());
        for (int i = 1; i <= count; i++) {
            jdbc.sql("INSERT INTO player_player(auction_id, first_name, role, created_at, updated_at) "
                            + "VALUES (:a, :name, 'BATSMAN', :now, :now)")
                    .param("a", auctionId).param("name", "Player" + i).param("now", now)
                    .update();
        }
    }

    private long registeredUser() {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "VALUES (:phone, 'Team', 'Owner', :now, :now)")
                .param("phone", "+91" + PHONE_SEQ.getAndIncrement())
                .param("now", Timestamp.from(Instant.now()))
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    private String createAuction(String token, String name, Instant start) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token, "req-create", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 2,
                  "maxPlayersPerTeam": 2,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(name, start));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        Matcher matcher = ID_FIELD.matcher(res.body());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    @SafeVarargs
    private List<HttpResponse<String>> race(Callable<HttpResponse<String>>... calls) throws Exception {
        CountDownLatch ready = new CountDownLatch(calls.length);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (Callable<HttpResponse<String>> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    await(go);
                    return call.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<HttpResponse<String>> results = new ArrayList<>();
            for (Future<HttpResponse<String>> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> send(String method, String path, String token, String requestId) throws Exception {
        return send(method, path, token, requestId, null);
    }

    private HttpResponse<String> send(String method, String path, String token, String requestId, String json)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertError(HttpResponse<String> res, int status, String code) {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(status);
        assertThat(res.body()).contains("\"errorCode\":\"" + code + "\"");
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

    @TestConfiguration(proxyBeanMethods = false)
    static class EventConfig {

        @Bean
        CompletedRecorder completedRecorder() {
            return new CompletedRecorder();
        }
    }

    static class CompletedRecorder {
        final List<AuctionCompleted> events = Collections.synchronizedList(new ArrayList<>());

        @EventListener
        void onCompleted(AuctionCompleted event) {
            events.add(event);
        }
    }
}
