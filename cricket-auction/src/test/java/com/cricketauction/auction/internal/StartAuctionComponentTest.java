package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionStarted;
import com.cricketauction.common.security.JwtProperties;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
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
 * Developer component test for FEAT-008 on real PostgreSQL with the real team and player modules: the Start
 * flow and its final_log, the {@code AuctionStarted} event after commit, violations JSON, the check order, the
 * one-LIVE-per-owner index under concurrent Starts (ADR-0018), and Start racing a team insert or a player delete
 * (BR-9, feature Testing hooks), and the team logo lock once LIVE (AC-26, FEAT-014).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, StartAuctionComponentTest.EventConfig.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class StartAuctionComponentTest {

    private static final Pattern ID_FIELD = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");
    private static final AtomicLong AUCTIONEER_SEQ = new AtomicLong(8_300_001L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9884400001L);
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
    TransactionTemplate tx;

    @Autowired
    StartedRecorder started;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void clearEvents() {
        started.events.clear();
    }

    @Test
    void startGoesLiveOncePublishesTheEventAfterCommitAndLogsIt(CapturedOutput output) throws Exception {
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        Instant scheduled = Instant.now().plusSeconds(86_400);
        String publicId = createAuction(token, "Start Cup", scheduled, 2, 2);
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        addAcceptedTeams(auctionId, 2);
        addPlayers(auctionId, 4);

        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + publicId + "/start", token, "req-start-ok");

        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(res.body()).contains("\"status\":\"LIVE\"", "\"version\":1", "\"startedEarly\":true",
                "\"canManage\":true");
        assertThat(res.body()).doesNotContain("startReadiness", "actionItems", "delayed", "serverTime");
        AuctionRow row = repository.findById(auctionId).orElseThrow();
        assertThat(row.startedAt()).isBefore(scheduled);
        assertThat(started.events).containsExactly(
                new AuctionStarted(auctionId, row.scheduledStartAt(), row.startedAt(), true));

        HttpResponse<String> view = send("GET", "/api/v1/auctions/" + publicId, null, "req-start-view");
        assertThat(view.body()).contains("\"status\":\"LIVE\"", "\"startedAt\"", "\"canManage\":false");
        assertThat(view.body()).doesNotContain("startReadiness", "actionItems", "startedEarly", "delayed");

        HttpResponse<String> again = send("POST", "/api/v1/auctions/" + publicId + "/start", token, "req-start-2");
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.body()).contains("\"errorCode\":\"AUCTION_NOT_STARTABLE\"");
        assertThat(repository.findById(auctionId).orElseThrow().startedAt()).isEqualTo(row.startedAt());
        assertThat(started.events).hasSize(1);

        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-start-ok") && l.contains("auction.lockForStart")
                && l.contains("auction.started") && l.contains("startedEarly=true"));
    }

    @Test
    void preconditionsProblemListsViolationsAndKeepsTheAuctionDraft(CapturedOutput output) throws Exception {
        // FEAT-008 AC-7 with one PENDING owner added (AC-2): T = 3, m = 4, M = 5, P = 12
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        String publicId = createAuction(token, "Short Cup", Instant.now().plusSeconds(86_400), 4, 5);
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        addAcceptedTeams(auctionId, 2);
        insertTeam(auctionId, "Pending XI", registeredUser(), "PENDING");
        addPlayers(auctionId, 12);

        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + publicId + "/start", token, "req-start-short");

        assertThat(res.statusCode()).isEqualTo(409);
        assertThat(res.body()).contains(
                "\"errorCode\":\"START_PRECONDITIONS_NOT_MET\"",
                "\"detail\":\"Auction can't be started: 1 team owner(s) have not accepted\"",
                "{\"code\":\"TEAM_OWNERS_NOT_ACCEPTED\",\"pending\":1,\"rejected\":0}",
                "{\"code\":\"NOT_ENOUGH_PLAYERS\",\"teams\":3,\"players\":12,\"requiredPlayers\":14,"
                        + "\"playersToAdd\":2,\"suggestedMinPlayersPerTeam\":2,\"suggestedMaxPlayersPerTeam\":null,"
                        + "\"suggestedMinAndMaxPlayersPerTeam\":null}");
        assertThat(repository.findById(auctionId).orElseThrow().version()).isZero();
        assertThat(started.events).isEmpty();
        assertThat(output.getOut()).contains("start.rejected").contains("teams=3 players=12 required=14");
    }

    @Test
    void checkOrderForUnknownIdsOtherUsersAndAnOwnerWithALiveAuction() throws Exception {
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        String live = startedAuction(token, "Live One");
        String draft = createAuction(token, "Draft Two", Instant.now().plusSeconds(86_400), 2, 2);
        long draftId = repository.findByPublicId(draft).orElseThrow().id();
        addAcceptedTeams(draftId, 2);
        addPlayers(draftId, 4);

        assertError(send("POST", "/api/v1/auctions/zZ9yY8xX7wW6/start", token, "r1"), 404, "AUCTION_NOT_FOUND");
        assertError(send("POST", "/api/v1/auctions/1/start", token, "r2"), 404, "AUCTION_NOT_FOUND");
        assertError(send("POST", "/api/v1/auctions/" + draft + "/start", token(AUCTIONEER_SEQ.getAndIncrement()),
                "r3"), 403, "NOT_AUCTION_OWNER");
        HttpResponse<String> blocked = send("POST", "/api/v1/auctions/" + draft + "/start", token, "r4");
        assertError(blocked, 409, "OWNER_HAS_LIVE_AUCTION");
        assertThat(blocked.body()).contains("\"liveAuctionId\":\"" + live + "\"");
        assertError(send("POST", "/api/v1/auctions/" + live + "/start", token, "r5"), 409, "AUCTION_NOT_STARTABLE");
        assertThat(repository.findById(draftId).orElseThrow().status().name()).isEqualTo("DRAFT");
    }

    @Test
    void theOneLiveIndexTurnsASecondConcurrentMarkLiveIntoFalseAndKeepsTheTransactionUsable() throws Exception {
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        long a1 = repository.findByPublicId(createAuction(token, "Race A", Instant.now().plusSeconds(86_400), 2, 2))
                .orElseThrow().id();
        String a2Public = createAuction(token, "Race B", Instant.now().plusSeconds(86_400), 2, 2);
        long a2 = repository.findByPublicId(a2Public).orElseThrow().id();
        String a1Public = repository.findById(a1).orElseThrow().publicId();

        CountDownLatch firstUpdated = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> tx.execute(s -> {
                boolean ok = repository.markLive(a1, Instant.now());
                firstUpdated.countDown();
                await(release);
                return ok;
            }));
            assertThat(firstUpdated.await(10, TimeUnit.SECONDS)).isTrue();
            Future<List<Object>> second = pool.submit(() -> tx.execute(s -> {
                boolean ok = repository.markLive(a2, Instant.now());
                return List.<Object>of(ok, repository.findLivePublicIdByOwner(owner).orElse(""));
            }));
            Thread.sleep(300);
            assertThat(second.isDone()).as("second UPDATE waits on the index entry").isFalse();
            release.countDown();

            assertThat(first.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(10, TimeUnit.SECONDS)).containsExactly(false, a1Public);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(repository.findById(a2).orElseThrow().status().name()).isEqualTo("DRAFT");
    }

    @Test
    void concurrentStartsOfTwoAuctionsOfOneOwnerLetExactlyOneGoLive() throws Exception {
        for (int run = 0; run < RACE_RUNS; run++) {
            String token = token(AUCTIONEER_SEQ.getAndIncrement());
            String a1 = readyAuction(token, "Pair A" + run);
            String a2 = readyAuction(token, "Pair B" + run);

            List<HttpResponse<String>> results = race(
                    () -> send("POST", "/api/v1/auctions/" + a1 + "/start", token, "pair-a"),
                    () -> send("POST", "/api/v1/auctions/" + a2 + "/start", token, "pair-b"));

            List<Integer> codes = results.stream().map(HttpResponse::statusCode).sorted().toList();
            assertThat(codes).as("run %d", run).containsExactly(200, 409);
            HttpResponse<String> loser = results.get(0).statusCode() == 409 ? results.get(0) : results.get(1);
            String winner = results.get(0).statusCode() == 200 ? a1 : a2;
            assertThat(loser.body()).contains("\"errorCode\":\"OWNER_HAS_LIVE_AUCTION\"",
                    "\"liveAuctionId\":\"" + winner + "\"");
        }
    }

    @Test
    void concurrentStartsOfOneAuctionGiveOne200AndOneNotStartable() throws Exception {
        for (int run = 0; run < RACE_RUNS; run++) {
            String token = token(AUCTIONEER_SEQ.getAndIncrement());
            String auction = readyAuction(token, "Twice " + run);

            List<HttpResponse<String>> results = race(
                    () -> send("POST", "/api/v1/auctions/" + auction + "/start", token, "twice-1"),
                    () -> send("POST", "/api/v1/auctions/" + auction + "/start", token, "twice-2"));

            assertThat(results.stream().map(HttpResponse::statusCode).sorted().toList()).containsExactly(200, 409);
            assertThat(results).anyMatch(r -> r.body().contains("\"errorCode\":\"AUCTION_NOT_STARTABLE\""));
        }
    }

    @Test
    void startAndATeamAddAreSerialized() throws Exception {
        // FEAT-008 AC-19 / BR-9: 2 accepted teams, m = M = 2, 4 players (eligible with 2 teams, not with 3)
        for (int run = 0; run < RACE_RUNS; run++) {
            String token = token(AUCTIONEER_SEQ.getAndIncrement());
            String auction = readyAuction(token, "Team Race " + run);
            String phone = localPhone(registeredUser());
            String teamJson = "{\"name\":\"Late Joiners\",\"ownerPhone\":\"" + phone + "\"}";

            List<HttpResponse<String>> results = race(
                    () -> send("POST", "/api/v1/auctions/" + auction + "/start", token, "race-start"),
                    () -> send("POST", "/api/v1/auctions/" + auction + "/teams", token, "race-team", teamJson));

            HttpResponse<String> start = results.get(0);
            HttpResponse<String> team = results.get(1);
            long teams = jdbc.sql("SELECT count(*) FROM team_team t JOIN auction_auction a ON a.id = t.auction_id "
                            + "WHERE a.public_id = :p").param("p", auction).query(Long.class).single();
            if (start.statusCode() == 200) {
                assertThat(team.statusCode()).as(team.body()).isEqualTo(409);
                assertThat(team.body()).contains("\"errorCode\":\"AUCTION_LOCKED\"");
                assertThat(teams).isEqualTo(2);
            } else {
                assertThat(team.statusCode()).as(team.body()).isEqualTo(201);
                assertThat(start.statusCode()).isEqualTo(409);
                assertThat(start.body()).contains("\"errorCode\":\"START_PRECONDITIONS_NOT_MET\"",
                        "\"detail\":\"Auction can't be started: 1 team owner(s) have not accepted\"",
                        "{\"code\":\"TEAM_OWNERS_NOT_ACCEPTED\",\"pending\":1,\"rejected\":0}",
                        "\"code\":\"NOT_ENOUGH_PLAYERS\"");
                assertThat(teams).isEqualTo(3);
            }
        }
    }

    @Test
    void startAndAPlayerDeleteAreSerialized() throws Exception {
        // BR-9: a delete either lands before Start (counted, Start refused) or after it (allowed while AVAILABLE)
        for (int run = 0; run < RACE_RUNS; run++) {
            String token = token(AUCTIONEER_SEQ.getAndIncrement());
            String auction = readyAuction(token, "Player Race " + run);
            long auctionId = repository.findByPublicId(auction).orElseThrow().id();
            long playerId = jdbc.sql("SELECT min(id) FROM player_player WHERE auction_id = :a")
                    .param("a", auctionId).query(Long.class).single();

            List<HttpResponse<String>> results = race(
                    () -> send("POST", "/api/v1/auctions/" + auction + "/start", token, "race-start"),
                    () -> send("DELETE", "/api/v1/auctions/" + auction + "/players/" + playerId, token, "race-del"));

            HttpResponse<String> start = results.get(0);
            assertThat(results.get(1).statusCode()).as(results.get(1).body()).isEqualTo(204);
            if (start.statusCode() != 200) {
                assertThat(start.statusCode()).isEqualTo(409);
                assertThat(start.body()).contains("\"code\":\"NOT_ENOUGH_PLAYERS\"", "\"players\":3",
                        "\"playersToAdd\":1");
                assertThat(repository.findById(auctionId).orElseThrow().status().name()).isEqualTo("DRAFT");
            }
        }
    }

    @Test
    void teamLogoUploadIsLockedOnceTheAuctionIsLive() throws Exception {
        // FEAT-008 AC-26 (FEAT-014 lock): T1 has a logo, T2 has none; after Start every upload is refused
        long owner = AUCTIONEER_SEQ.getAndIncrement();
        String token = token(owner);
        String publicId = createAuction(token, "Logo Cup", Instant.now().plusSeconds(86_400), 2, 2);
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        long o1 = registeredUser();
        long t1 = insertTeam(auctionId, "Team 1", o1, "ACCEPTED");
        long t2 = insertTeam(auctionId, "Team 2", registeredUser(), "ACCEPTED");
        addPlayers(auctionId, 4);
        String logo1 = "/api/v1/auctions/" + publicId + "/teams/" + t1 + "/logo";
        String logo2 = "/api/v1/auctions/" + publicId + "/teams/" + t2 + "/logo";
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4};
        byte[] png = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 5, 6};
        assertThat(uploadLogo(logo1, token, "logo-draft", jpeg).statusCode()).isEqualTo(200);
        String t1Key = logoKey(t1);

        assertThat(send("POST", "/api/v1/auctions/" + publicId + "/start", token, "logo-start").statusCode())
                .isEqualTo(200);

        assertError(uploadLogo(logo1, token, "logo-live-1", png), 409, "AUCTION_LOCKED");
        assertError(uploadLogo(logo2, token, "logo-live-2", png), 409, "AUCTION_LOCKED");
        assertError(uploadLogo(logo1, token(AUCTIONEER_SEQ.getAndIncrement()), "logo-live-b", png),
                403, "NOT_AUCTION_OWNER");
        assertError(uploadLogo(logo1, token(o1), "logo-live-o1", png), 403, "NOT_AUCTION_OWNER");
        assertThat(logoKey(t1)).isEqualTo(t1Key);
        assertThat(logoKey(t2)).isNull();

        HttpResponse<byte[]> get = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + logo1))
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(get.statusCode()).isEqualTo(200);
        assertThat(get.body()).isEqualTo(jpeg);
        HttpResponse<String> teams = send("GET", "/api/v1/auctions/" + publicId + "/teams", token, "logo-teams");
        assertThat(teams.body()).contains("\"logoUrl\":null");
    }

    private String logoKey(long teamId) {
        return jdbc.sql("SELECT logo_key FROM team_team WHERE id = :id").param("id", teamId)
                .query(String.class).optional().orElse(null);
    }

    private HttpResponse<String> uploadLogo(String path, String token, String requestId, byte[] image)
            throws Exception {
        String boundary = "----StartLogoBoundary";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean isPng = image[0] == (byte) 0x89;
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"logo"
                + (isPng ? ".png" : ".jpg") + "\"\r\nContent-Type: " + (isPng ? "image/png" : "image/jpeg")
                + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(image);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String readyAuction(String token, String name) throws Exception {
        String publicId = createAuction(token, name, Instant.now().plusSeconds(86_400), 2, 2);
        long auctionId = repository.findByPublicId(publicId).orElseThrow().id();
        addAcceptedTeams(auctionId, 2);
        addPlayers(auctionId, 4);
        return publicId;
    }

    private String startedAuction(String token, String name) throws Exception {
        String publicId = readyAuction(token, name);
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + publicId + "/start", token, "req-setup");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        return publicId;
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

    private void addAcceptedTeams(long auctionId, int count) {
        for (int i = 1; i <= count; i++) {
            insertTeam(auctionId, "Team " + i, registeredUser(), "ACCEPTED");
        }
    }

    private long insertTeam(long auctionId, String name, long ownerUserId, String ownerStatus) {
        Timestamp now = Timestamp.from(Instant.now());
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                        + "VALUES (:a, :name, :owner, :status, :now, :now)")
                .param("a", auctionId).param("name", name).param("owner", ownerUserId)
                .param("status", ownerStatus).param("now", now)
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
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

    private String localPhone(long userId) {
        String e164 = jdbc.sql("SELECT phone_e164 FROM auth_user WHERE id = :id")
                .param("id", userId).query(String.class).single();
        return e164.substring(3);
    }

    private String createAuction(String token, String name, Instant start, int min, int max) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token, "req-create", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": %d,
                  "maxPlayersPerTeam": %d,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(name, start, min, max));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        Matcher matcher = ID_FIELD.matcher(res.body());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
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
        StartedRecorder startedRecorder() {
            return new StartedRecorder();
        }
    }

    static class StartedRecorder {
        final List<AuctionStarted> events = Collections.synchronizedList(new ArrayList<>());

        @EventListener
        void onStarted(AuctionStarted event) {
            events.add(event);
        }
    }
}
