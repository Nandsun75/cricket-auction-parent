package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.auction.ParticipationProvider;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamParticipation;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.web.ApiException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Developer component test for FEAT-002 on real PostgreSQL: CRUD HTTP flow, 409 PLAYER_PRICES_OUT_OF_RANGE,
 * 409 BULK_UPLOAD_IN_PROGRESS + AuctionDeleting synchronous event, ParticipationProvider list integration,
 * AuctionGuard scopes (incl. TEAM_OWNER_RESPONSE, LOTS, lockForAdd), AuctionDirectory, PUT check order,
 * concurrent PUTs, and final_log output.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, AuctionComponentTest.StubProvidersConfig.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class AuctionComponentTest {

    private static final Pattern ID_FIELD = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    AuctionGuard guard;

    @Autowired
    AuctionDirectory directory;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    StubPlayerCountProvider stubPlayerCounts;

    @Autowired
    StubParticipationProvider stubParticipations;

    @Autowired
    DeletingEventRecorder deletingRecorder;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void resetStubs() {
        stubPlayerCounts.reset();
        stubParticipations.reset();
        deletingRecorder.clear();
    }

    @Test
    void crudFlowWithSlabsEmitsFinalLogAndPublishesAuctionDeletingEvent(CapturedOutput output) throws Exception {
        String tokenA = token(9001L, List.of("AUCTIONEER"));
        String start = Instant.now().plusSeconds(86_400).toString();

        HttpResponse<String> created = send("POST", "/api/v1/auctions", tokenA, "req-crud-create", """
                {
                  "name": "City Premier League 2027",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 1000,
                  "bidIncrement": 500,
                  "bidSlabs": [
                    { "fromAmount": 50000, "increment": 5000 },
                    { "fromAmount": 10000, "increment": 1000 }
                  ]
                }
                """.formatted(start));
        assertThat(created.statusCode()).isEqualTo(201);
        String publicId = extractId(created.body());
        assertThat(created.headers().firstValue("Location")).contains("/api/v1/auctions/" + publicId);

        // AuctionDirectory read methods
        AuctionRef ref = directory.find(publicId);
        assertThat(ref.publicId()).isEqualTo(publicId);
        assertThat(ref.ownerUserId()).isEqualTo(9001L);
        assertThat(ref.minBid()).isEqualTo(1_000L);
        assertThat(ref.budgetPerTeam()).isEqualTo(100_000L);
        assertThat(ref.maxPlayersPerTeam()).isEqualTo(15);
        assertThat(directory.findById(ref.id())).isEqualTo(ref);
        assertThat(directory.findStatusesByIds(List.of(ref.id()))).containsEntry(ref.id(), AuctionStatus.DRAFT);

        BidRules rules = directory.bidRules(ref.id());
        assertThat(rules.minBid()).isEqualTo(1_000L);
        assertThat(rules.bidIncrement()).isEqualTo(500L);
        assertThat(rules.minPlayersPerTeam()).isEqualTo(11);
        assertThat(rules.maxPlayersPerTeam()).isEqualTo(15);
        assertThat(rules.slabs()).containsExactly(
                new BidSlab(10_000L, 1_000L),
                new BidSlab(50_000L, 5_000L));

        // Delete blocked while bulk upload running -> 409 BULK_UPLOAD_IN_PROGRESS
        stubPlayerCounts.bulkRunning.set(true);
        HttpResponse<String> blockedDelete = send("DELETE", "/api/v1/auctions/" + publicId, tokenA, "req-crud-del-blk", null);
        assertThat(blockedDelete.statusCode()).isEqualTo(409);
        assertThat(blockedDelete.body()).contains("\"errorCode\":\"BULK_UPLOAD_IN_PROGRESS\"");
        assertThat(deletingRecorder.deletedIds).isEmpty();

        // Delete succeeds when bulk upload not running -> 204 + AuctionDeleting event fired
        stubPlayerCounts.bulkRunning.set(false);
        HttpResponse<String> deleted = send("DELETE", "/api/v1/auctions/" + publicId, tokenA, "req-crud-del", null);
        assertThat(deleted.statusCode()).isEqualTo(204);
        assertThat(deletingRecorder.deletedIds).containsExactly(ref.id());

        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-crud-create") && l.contains("auction.created"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-crud-del") && l.contains("auction.deleted"));
    }

    @Test
    void putReturns409PlayerPricesOutOfRangeAndRollsBackWhenBasePricesViolated() throws Exception {
        String tokenA = token(9002L, List.of("AUCTIONEER"));
        String start = Instant.now().plusSeconds(86_400).toString();
        String publicId = createSimple(tokenA, "Price Range Cup", start);

        stubPlayerCounts.violations.set(new PlayerCountProvider.BasePriceViolations(2, 1));

        HttpResponse<String> conflict = send("PUT", "/api/v1/auctions/" + publicId, tokenA, "req-price-oor", """
                {
                  "name": "Changed Name",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 200000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 5000,
                  "bidIncrement": 1000,
                  "version": 0
                }
                """.formatted(start));

        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(conflict.body())
                .contains("\"errorCode\":\"PLAYER_PRICES_OUT_OF_RANGE\"")
                .contains("\"playersBelowMinBid\":2")
                .contains("\"playersAboveBudget\":1");

        // Verify rollback: old name, old minBid, version still 0
        HttpResponse<String> after = send("GET", "/api/v1/auctions/" + publicId, tokenA, "req-price-get", null);
        assertThat(after.statusCode()).isEqualTo(200);
        assertThat(after.body())
                .contains("\"name\":\"Price Range Cup\"")
                .contains("\"minBid\":1000")
                .contains("\"version\":0");
    }

    @Test
    void listIntegratesParticipationProviderForTeamOwnerAndPlayerRolesAndRoleFilter() throws Exception {
        long userA = 9003L;
        long userB = 9004L;
        String tokenA = token(userA, List.of("AUCTIONEER"));
        String tokenB = token(userB, List.of("AUCTIONEER"));
        String start1 = Instant.now().plusSeconds(86_400).toString();
        String start2 = Instant.now().plusSeconds(172_800).toString();

        String aOwned = createSimple(tokenA, "A Owned", start1);
        String bOwned = createSimple(tokenB, "B Owned", start2);
        AuctionRef aRef = directory.find(aOwned);
        AuctionRef bRef = directory.find(bOwned);

        // User A is TEAM_OWNER (REJECTED, Q41!) + PLAYER in B's auction, and also PLAYER in A's own auction
        stubParticipations.entries.set(List.of(
                new AuctionParticipation(bRef.id(), ParticipationRole.TEAM_OWNER,
                        new TeamParticipation(77L, "Royal Strikers", "REJECTED")),
                new AuctionParticipation(bRef.id(), ParticipationRole.PLAYER, null),
                new AuctionParticipation(aRef.id(), ParticipationRole.PLAYER, null)));

        HttpResponse<String> listAll = send("GET", "/api/v1/auctions", tokenA, "req-part-all", null);
        assertThat(listAll.statusCode()).isEqualTo(200);
        // A's own auction: canManage=true, myRoles=[AUCTIONEER, PLAYER], myTeam=null
        assertThat(listAll.body())
                .contains("\"id\":\"" + aOwned + "\"")
                .contains("\"myRoles\":[\"AUCTIONEER\",\"PLAYER\"]")
                // B's auction: canManage=false, myRoles=[TEAM_OWNER, PLAYER], myTeam with REJECTED
                .contains("\"id\":\"" + bOwned + "\"")
                .contains("\"canManage\":false")
                .contains("\"myRoles\":[\"TEAM_OWNER\",\"PLAYER\"]")
                .contains("\"ownerStatus\":\"REJECTED\"");

        // Role filter TEAM_OWNER returns only B's auction
        HttpResponse<String> onlyOwner = send("GET", "/api/v1/auctions?role=TEAM_OWNER", tokenA, "req-part-to", null);
        assertThat(onlyOwner.statusCode()).isEqualTo(200);
        assertThat(onlyOwner.body()).contains(bOwned).doesNotContain(aOwned);
    }

    @Test
    void auctionGuardEnforcesAllScopesAndLockForAddAcrossDraftLiveCompleted() throws Exception {
        long owner = 9005L;
        long other = 9006L;
        String tokenOwner = token(owner, List.of("AUCTIONEER"));
        String publicId = createSimple(tokenOwner, "Guard Cup", Instant.now().plusSeconds(86_400).toString());
        AuctionRef ref = directory.find(publicId);

        // DRAFT: TEAMS, PLAYERS, PLAYER_BULK_UPLOAD, AUCTION_SETTINGS allowed; LOTS -> AUCTION_NOT_LIVE
        tx.executeWithoutResult(s -> {
            assertThat(guard.lockForChange(publicId, owner, ChangeScope.TEAMS).id()).isEqualTo(ref.id());
            assertThat(guard.lockForAdd(publicId, owner, ChangeScope.TEAMS).id()).isEqualTo(ref.id());
            assertThat(guard.lockForChange(publicId, owner, ChangeScope.PLAYERS).id()).isEqualTo(ref.id());
            assertThat(guard.lockForChange(publicId, owner, ChangeScope.PLAYER_BULK_UPLOAD).id()).isEqualTo(ref.id());
            assertThat(guard.lockForChange(publicId, other, ChangeScope.TEAM_OWNER_RESPONSE).status())
                    .isEqualTo(AuctionStatus.DRAFT);
        });
        assertGuardError(() -> guard.lockForChange(publicId, other, ChangeScope.TEAMS), 403, "NOT_AUCTION_OWNER");
        assertGuardError(() -> guard.lockForChange(publicId, owner, ChangeScope.LOTS), 409, "AUCTION_NOT_LIVE");

        // Transition to LIVE
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :now WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", ref.id()).update();

        tx.executeWithoutResult(s -> {
            assertThat(guard.lockForChange(publicId, owner, ChangeScope.PLAYERS).status()).isEqualTo(AuctionStatus.LIVE);
            assertThat(guard.lockForChange(publicId, owner, ChangeScope.LOTS).status()).isEqualTo(AuctionStatus.LIVE);
            // TEAM_OWNER_RESPONSE does NOT throw AUCTION_LOCKED — returns ref with LIVE so team checks order (ADR-0015)
            assertThat(guard.lockForChange(publicId, other, ChangeScope.TEAM_OWNER_RESPONSE).status())
                    .isEqualTo(AuctionStatus.LIVE);
        });
        assertGuardError(() -> guard.lockForChange(publicId, owner, ChangeScope.TEAMS), 409, "AUCTION_LOCKED");
        assertGuardError(() -> guard.lockForChange(publicId, owner, ChangeScope.PLAYER_BULK_UPLOAD), 409, "AUCTION_LOCKED");

        // PUT on LIVE with past start time still answers 409 AUCTION_LOCKED before BR-7 (clarified BR-18!)
        HttpResponse<String> lockedPut = send("PUT", "/api/v1/auctions/" + publicId, tokenOwner, "req-put-live", """
                {
                  "name": "Try Edit Live",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 1000,
                  "bidIncrement": 500,
                  "version": 0
                }
                """.formatted(Instant.now().minusSeconds(60)));
        assertThat(lockedPut.statusCode()).isEqualTo(409);
        assertThat(lockedPut.body()).contains("\"errorCode\":\"AUCTION_LOCKED\"");

        // Transition to COMPLETED
        jdbc.sql("UPDATE auction_auction SET status = 'COMPLETED', completed_at = :now WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", ref.id()).update();

        tx.executeWithoutResult(s ->
                assertThat(guard.lockForChange(publicId, other, ChangeScope.TEAM_OWNER_RESPONSE).status())
                        .isEqualTo(AuctionStatus.COMPLETED));
        assertGuardError(() -> guard.lockForChange(publicId, owner, ChangeScope.PLAYERS), 409, "AUCTION_LOCKED");
        assertGuardError(() -> guard.lockForChange(publicId, owner, ChangeScope.LOTS), 409, "AUCTION_NOT_LIVE");
    }

    @Test
    void completeReturns409BiddingInProgressWhenPlayerCountProviderReportsInBidding() throws Exception {
        long owner = 9010L;
        String tokenA = token(owner, List.of("AUCTIONEER"));
        String publicId = createSimple(tokenA, "Bidding Cup", Instant.now().plusSeconds(86_400).toString());
        AuctionRef ref = directory.find(publicId);
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :now, version = 1 WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", ref.id()).update();

        stubPlayerCounts.inBidding.set(true);
        HttpResponse<String> blocked = send("POST", "/api/v1/auctions/" + publicId + "/complete",
                tokenA, "req-comp-bid", null);
        assertThat(blocked.statusCode()).isEqualTo(409);
        assertThat(blocked.body()).contains("\"errorCode\":\"BIDDING_IN_PROGRESS\"");
        assertThat(directory.find(publicId).status()).isEqualTo(AuctionStatus.LIVE);
    }

    @Test
    void putCheckOrderReturns404And403BeforeStartTimeRange() throws Exception {
        String tokenA = token(9007L, List.of("AUCTIONEER"));
        String tokenB = token(9008L, List.of("AUCTIONEER"));
        String publicId = createSimple(tokenA, "Order Cup", Instant.now().plusSeconds(86_400).toString());
        String past = Instant.now().minusSeconds(60).toString();
        String bodyWithPastStart = """
                {
                  "name": "Renamed",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 1000,
                  "bidIncrement": 500,
                  "version": 0
                }
                """.formatted(past);

        // Unknown id -> 404 AUCTION_NOT_FOUND (even with past start time)
        HttpResponse<String> missing = send("PUT", "/api/v1/auctions/ZZZZZZZZZZZZ", tokenA, "req-ord-404", bodyWithPastStart);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.body()).contains("\"errorCode\":\"AUCTION_NOT_FOUND\"");

        // Non-owner -> 403 NOT_AUCTION_OWNER (even with past start time)
        HttpResponse<String> nonOwner = send("PUT", "/api/v1/auctions/" + publicId, tokenB, "req-ord-403", bodyWithPastStart);
        assertThat(nonOwner.statusCode()).isEqualTo(403);
        assertThat(nonOwner.body()).contains("\"errorCode\":\"NOT_AUCTION_OWNER\"");

        // Owner on DRAFT with past start time -> 400 START_TIME_NOT_IN_FUTURE (even with stale version 99)
        HttpResponse<String> pastStart = send("PUT", "/api/v1/auctions/" + publicId, tokenA, "req-ord-400",
                bodyWithPastStart.replace("\"version\": 0", "\"version\": 99"));
        assertThat(pastStart.statusCode()).isEqualTo(400);
        assertThat(pastStart.body()).contains("\"errorCode\":\"START_TIME_NOT_IN_FUTURE\"");
    }

    @Test
    void concurrentPutsProduceExactlyOne200AndOne409ConcurrentUpdate() throws Exception {
        String tokenA = token(9009L, List.of("AUCTIONEER"));
        String start = Instant.now().plusSeconds(86_400).toString();
        String publicId = createSimple(tokenA, "Race Cup", start);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> task1 = () -> runPut(ready, go, publicId, tokenA, "Winner One", start);
            Callable<Integer> task2 = () -> runPut(ready, go, publicId, tokenA, "Winner Two", start);
            Future<Integer> f1 = pool.submit(task1);
            Future<Integer> f2 = pool.submit(task2);
            ready.await();
            go.countDown();
            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
    }

    private int runPut(CountDownLatch ready, CountDownLatch go, String publicId, String token,
                       String name, String start) throws Exception {
        ready.countDown();
        go.await();
        HttpResponse<String> response = send("PUT", "/api/v1/auctions/" + publicId, token, "req-race-" + name.length(), """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 1000,
                  "bidIncrement": 500,
                  "version": 0
                }
                """.formatted(name, start));
        return response.statusCode();
    }

    private String createSimple(String token, String name, String start) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token, "req-create", """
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
        return extractId(res.body());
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

    private String token(long userId, List<String> roles) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("roles", roles)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static String extractId(String json) {
        Matcher matcher = ID_FIELD.matcher(json);
        assertThat(matcher.find()).as("id in %s", json).isTrue();
        return matcher.group(1);
    }

    private void assertGuardError(Runnable action, int status, String code) {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> action.run()))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status().value()).isEqualTo(status);
                    assertThat(api.errorCode()).isEqualTo(code);
                });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubProvidersConfig {

        @Bean
        @Primary
        StubPlayerCountProvider stubPlayerCountProvider() {
            return new StubPlayerCountProvider();
        }

        @Bean
        StubParticipationProvider stubParticipationProvider() {
            return new StubParticipationProvider();
        }

        @Bean
        DeletingEventRecorder deletingEventRecorder() {
            return new DeletingEventRecorder();
        }
    }

    static class StubPlayerCountProvider implements PlayerCountProvider {
        final AtomicBoolean bulkRunning = new AtomicBoolean(false);
        final AtomicBoolean inBidding = new AtomicBoolean(false);
        final AtomicReference<BasePriceViolations> violations = new AtomicReference<>(BasePriceViolations.NONE);

        @Override
        public int countAvailablePlayers(long auctionId) {
            return 0;
        }

        @Override
        public boolean isBulkUploadRunning(long auctionId) {
            return bulkRunning.get();
        }

        @Override
        public boolean hasPlayerInBidding(long auctionId) {
            return inBidding.get();
        }

        @Override
        public BasePriceViolations basePriceViolations(long auctionId, long minBid, long budgetPerTeam) {
            return violations.get();
        }

        void reset() {
            bulkRunning.set(false);
            inBidding.set(false);
            violations.set(BasePriceViolations.NONE);
        }
    }

    static class StubParticipationProvider implements ParticipationProvider {
        final AtomicReference<List<AuctionParticipation>> entries = new AtomicReference<>(List.of());

        @Override
        public List<AuctionParticipation> participations(long userId) {
            return entries.get();
        }

        void reset() {
            entries.set(List.of());
        }
    }

    static class DeletingEventRecorder {
        final List<Long> deletedIds = new ArrayList<>();

        @EventListener
        void onDeleting(AuctionDeleting event) {
            deletedIds.add(event.auctionId());
        }

        void clear() {
            deletedIds.clear();
        }
    }
}
