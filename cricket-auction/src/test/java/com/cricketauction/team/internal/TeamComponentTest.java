package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.team.TeamDirectory;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * Developer component test for FEAT-003 on real PostgreSQL: full CRUD HTTP flow, phoneMasked visibility,
 * invalid JWT on public GET, ownerPhone masking in final_log, AuctionDeleting cleanup, TeamCountProvider /
 * TeamDirectory wiring, concurrent PUT / POST races, and the FEAT-017 owner accept / reject flow into the owner's
 * auction list, startReadiness and the auctioneer's actionItems.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class TeamComponentTest {

    private static final Pattern AUCTION_ID_FIELD = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9110000001L);

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    TeamCountProvider teamCountProvider;

    @Autowired
    TeamDirectory teamDirectory;

    @Autowired
    JsonMapper jsonMapper;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void crudVisibilityMaskingAndAuctionDeletingFlow(CapturedOutput output) throws Exception {
        UserFixture a = createUser("Arjun", "Rao");
        UserFixture b = createUser("Bala", "Nair");
        UserFixture o1 = createUser("Ravi", "Kumar");
        UserFixture o2 = createUser("Suresh", null);
        UserFixture o3 = createUser("Vikram", "Singh");

        String tokenA = token(a.id(), List.of("AUCTIONEER"));
        String tokenB = token(b.id(), List.of("AUCTIONEER"));
        String tokenO1 = token(o1.id(), List.of("AUCTIONEER"));
        String auctionId = createAuction(tokenA, "Team Flow Cup");

        // Invalid token on public GET -> 401
        HttpResponse<String> badTokenGet = send("GET", "/api/v1/auctions/" + auctionId + "/teams",
                "abc.def.ghi", "req-bad-jwt", null);
        assertThat(badTokenGet.statusCode()).isEqualTo(401);

        // Invalid 9-digit ownerPhone -> 400 and masked in final_log
        HttpResponse<String> badPhone = send("POST", "/api/v1/auctions/" + auctionId + "/teams",
                tokenA, "req-bad-phone", "{\"name\":\"Hawks\",\"ownerPhone\":\"987654321\"}");
        assertThat(badPhone.statusCode()).isEqualTo(400);
        assertThat(badPhone.body()).contains("\"errorCode\":\"VALIDATION_FAILED\"");

        // Add T1 (O1) and T2 (O2, no last name)
        HttpResponse<String> c1 = send("POST", "/api/v1/auctions/" + auctionId + "/teams",
                tokenA, "req-team-c1", "{\"name\":\"  Hyderabad Hawks  \",\"ownerPhone\":\"" + o1.localPhone() + "\"}");
        assertThat(c1.statusCode()).isEqualTo(201);
        JsonNode t1Json = jsonMapper.readTree(c1.body());
        long t1Id = t1Json.get("id").asLong();
        assertThat(c1.headers().firstValue("Location"))
                .contains("/api/v1/auctions/" + auctionId + "/teams/" + t1Id);
        assertThat(t1Json.get("owner").get("name").asText()).isEqualTo("Ravi Kumar");
        assertThat(t1Json.get("owner").get("phoneMasked").asText()).isEqualTo(masked(o1.localPhone()));
        assertThat(t1Json.get("logoUrl").isNull()).isTrue();

        HttpResponse<String> c2 = send("POST", "/api/v1/auctions/" + auctionId + "/teams",
                tokenA, "req-team-c2", "{\"name\":\"Mumbai Kings\",\"ownerPhone\":\"" + o2.localPhone() + "\"}");
        assertThat(c2.statusCode()).isEqualTo(201);
        JsonNode t2Json = jsonMapper.readTree(c2.body());
        long t2Id = t2Json.get("id").asLong();
        assertThat(t2Json.get("owner").get("name").asText()).isEqualTo("Suresh");

        // Visibility matrix on list
        JsonNode listAsO1 = jsonMapper.readTree(
                send("GET", "/api/v1/auctions/" + auctionId + "/teams", tokenO1, "req-list-o1", null).body());
        assertThat(listAsO1.get(0).get("owner").has("phoneMasked")).isTrue();
        assertThat(listAsO1.get(1).get("owner").has("phoneMasked")).isFalse();

        JsonNode listAsAnon = jsonMapper.readTree(
                send("GET", "/api/v1/auctions/" + auctionId + "/teams", null, "req-list-anon", null).body());
        assertThat(listAsAnon.get(0).get("owner").has("phoneMasked")).isFalse();
        assertThat(listAsAnon.get(1).get("owner").has("phoneMasked")).isFalse();

        // Owner O1 and other user B cannot edit/delete -> 403 NOT_AUCTION_OWNER
        HttpResponse<String> ownerEdit = send("PUT", "/api/v1/auctions/" + auctionId + "/teams/" + t1Id,
                tokenO1, "req-o1-put", "{\"name\":\"X\",\"ownerPhone\":\"" + o1.localPhone() + "\",\"version\":0}");
        assertThat(ownerEdit.statusCode()).isEqualTo(403);
        assertThat(ownerEdit.body()).contains("\"errorCode\":\"NOT_AUCTION_OWNER\"");

        HttpResponse<String> bDelete = send("DELETE", "/api/v1/auctions/" + auctionId + "/teams/" + t1Id,
                tokenB, "req-b-del", null);
        assertThat(bDelete.statusCode()).isEqualTo(403);

        // Edit T1: rename in same/other case and reassign owner to O3
        HttpResponse<String> putT1 = send("PUT", "/api/v1/auctions/" + auctionId + "/teams/" + t1Id,
                tokenA, "req-a-put",
                "{\"name\":\"Hyderabad HAWKS\",\"ownerPhone\":\"" + o3.localPhone() + "\",\"version\":0}");
        assertThat(putT1.statusCode()).isEqualTo(200);
        JsonNode putJson = jsonMapper.readTree(putT1.body());
        assertThat(putJson.get("version").asLong()).isEqualTo(1L);
        assertThat(putJson.get("owner").get("name").asText()).isEqualTo("Vikram Singh");
        assertThat(putJson.get("owner").get("status").asText()).isEqualTo("PENDING");

        // Real TeamCountProvider and TeamDirectory wired in context
        Long internalAuctionId = jdbc.sql("SELECT id FROM auction_auction WHERE public_id = :pid")
                .param("pid", auctionId).query(Long.class).single();
        assertThat(teamCountProvider.countTeams(internalAuctionId)).isEqualTo(2);
        assertThat(teamDirectory.findByAuctionId(internalAuctionId)).hasSize(2);

        // Delete T2 -> 204; O2 can now own another team; deleting auction deletes remaining teams
        assertThat(send("DELETE", "/api/v1/auctions/" + auctionId + "/teams/" + t2Id, tokenA, "req-del-t2", null)
                .statusCode()).isEqualTo(204);
        assertThat(teamCountProvider.countTeams(internalAuctionId)).isEqualTo(1);

        assertThat(send("DELETE", "/api/v1/auctions/" + auctionId, tokenA, "req-del-auction", null).statusCode())
                .isEqualTo(204);
        assertThat(teamCountProvider.countTeams(internalAuctionId)).isZero();
        assertThat(send("GET", "/api/v1/auctions/" + auctionId + "/teams", null, "req-after-del", null).statusCode())
                .isEqualTo(404);

        // final_log masked ownerPhone even on 9-digit invalid request
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs)
                .anyMatch(l -> l.contains("req-bad-phone") && l.contains("\\\"ownerPhone\\\":\\\"****\\\"")
                        && !l.contains("987654321"))
                .anyMatch(l -> l.contains("req-team-c1") && !l.contains(o1.localPhone()));
    }

    @Test
    void concurrentPutAndDuplicatePostRacesResolveCleanly() throws Exception {
        UserFixture a = createUser("Race", "Owner");
        UserFixture o1 = createUser("Owner", "One");
        UserFixture o2 = createUser("Owner", "Two");
        String tokenA = token(a.id(), List.of("AUCTIONEER"));
        String auctionId = createAuction(tokenA, "Race Teams Cup");

        // Concurrent POST with same name -> one 201, one 409 TEAM_NAME_TAKEN
        List<HttpResponse<String>> sameName = runConcurrently(
                () -> send("POST", "/api/v1/auctions/" + auctionId + "/teams", tokenA, "req-sn-1",
                        "{\"name\":\"Pune Panthers\",\"ownerPhone\":\"" + o1.localPhone() + "\"}"),
                () -> send("POST", "/api/v1/auctions/" + auctionId + "/teams", tokenA, "req-sn-2",
                        "{\"name\":\"pune panthers\",\"ownerPhone\":\"" + o2.localPhone() + "\"}"));
        assertThat(sameName).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        assertThat(sameName.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow().body())
                .contains("\"errorCode\":\"TEAM_NAME_TAKEN\"");

        // Concurrent POST with same owner -> one 201, one 409 OWNER_ALREADY_HAS_TEAM
        UserFixture o3 = createUser("Owner", "Three");
        List<HttpResponse<String>> sameOwner = runConcurrently(
                () -> send("POST", "/api/v1/auctions/" + auctionId + "/teams", tokenA, "req-so-1",
                        "{\"name\":\"Delhi Dragons\",\"ownerPhone\":\"" + o3.localPhone() + "\"}"),
                () -> send("POST", "/api/v1/auctions/" + auctionId + "/teams", tokenA, "req-so-2",
                        "{\"name\":\"Kolkata Knights\",\"ownerPhone\":\"" + o3.localPhone() + "\"}"));
        assertThat(sameOwner).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        assertThat(sameOwner.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow().body())
                .contains("\"errorCode\":\"OWNER_ALREADY_HAS_TEAM\"");

        // Concurrent PUT on the first team at version 0 -> one 200, one 409 CONCURRENT_UPDATE
        long teamId = jsonMapper.readTree(
                sameName.stream().filter(r -> r.statusCode() == 201).findFirst().orElseThrow().body())
                .get("id").asLong();
        String winnerOwner = sameName.get(0).statusCode() == 201 ? o1.localPhone() : o2.localPhone();
        List<HttpResponse<String>> putRace = runConcurrently(
                () -> send("PUT", "/api/v1/auctions/" + auctionId + "/teams/" + teamId, tokenA, "req-put-1",
                        "{\"name\":\"Panthers A\",\"ownerPhone\":\"" + winnerOwner + "\",\"version\":0}"),
                () -> send("PUT", "/api/v1/auctions/" + auctionId + "/teams/" + teamId, tokenA, "req-put-2",
                        "{\"name\":\"Panthers B\",\"ownerPhone\":\"" + winnerOwner + "\",\"version\":0}"));
        assertThat(putRace).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
        assertThat(putRace.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow().body())
                .contains("\"errorCode\":\"CONCURRENT_UPDATE\"");
    }

    @Test
    void ownerAcceptRejectFlowsIntoOwnerListStartReadinessAndActionItems(CapturedOutput output) throws Exception {
        UserFixture a = createUser("Anil", "Rao");
        UserFixture o1 = createUser("Kiran", "Das");
        UserFixture o2 = createUser("Manoj", null);
        String tokenA = token(a.id(), List.of("AUCTIONEER"));
        String tokenO1 = token(o1.id(), List.of("AUCTIONEER"));
        String tokenO2 = token(o2.id(), List.of("AUCTIONEER"));
        String auctionId = createAuction(tokenA, "Invitation Cup");
        String teams = "/api/v1/auctions/" + auctionId + "/teams";

        long t1 = jsonMapper.readTree(send("POST", teams, tokenA, "req-inv-t1",
                "{\"name\":\"Kochi Kites\",\"ownerPhone\":\"" + o1.localPhone() + "\"}").body()).get("id").asLong();
        long t2 = jsonMapper.readTree(send("POST", teams, tokenA, "req-inv-t2",
                "{\"name\":\"Surat Suns\",\"ownerPhone\":\"" + o2.localPhone() + "\"}").body()).get("id").asLong();

        // O1 accepts (a body is ignored), then accepts again: idempotent
        HttpResponse<String> accept = send("POST", teams + "/" + t1 + "/accept", tokenO1, "req-inv-acc",
                "{\"status\":\"REJECTED\"}");
        assertThat(accept.statusCode()).isEqualTo(200);
        JsonNode accepted = jsonMapper.readTree(accept.body());
        assertThat(accepted.get("owner").get("status").asText()).isEqualTo("ACCEPTED");
        assertThat(accepted.get("owner").get("phoneMasked").asText()).isEqualTo(masked(o1.localPhone()));
        assertThat(accepted.get("version").asLong()).isEqualTo(1L);
        Timestamp respondedAt = jdbc.sql("SELECT owner_responded_at FROM team_team WHERE id = :id")
                .param("id", t1).query(Timestamp.class).single();
        assertThat(respondedAt).isNotNull();
        HttpResponse<String> again = send("POST", teams + "/" + t1 + "/accept", tokenO1, "req-inv-acc2", null);
        assertThat(jsonMapper.readTree(again.body()).get("version").asLong()).isEqualTo(1L);

        // Not the team's owner: the auctioneer and the other owner
        for (String token : List.of(tokenA, tokenO2)) {
            HttpResponse<String> notOwner = send("POST", teams + "/" + t1 + "/reject", token, "req-inv-no", null);
            assertThat(notOwner.statusCode()).isEqualTo(403);
            assertThat(notOwner.body()).contains("\"errorCode\":\"NOT_TEAM_OWNER\"");
        }
        assertThat(send("POST", teams + "/abc/accept", tokenO1, "req-inv-abc", null).statusCode()).isEqualTo(404);
        assertThat(send("POST", "/api/v1/auctions/zZzZzZzZzZzZ/teams/" + t1 + "/accept", tokenO1, "req-inv-404",
                null).body()).contains("\"errorCode\":\"AUCTION_NOT_FOUND\"");

        // O2 declines: the auction stays in O2's list, marked REJECTED, also with ?role=TEAM_OWNER
        assertThat(send("POST", teams + "/" + t2 + "/reject", tokenO2, "req-inv-rej", null).statusCode())
                .isEqualTo(200);
        HttpResponse<String> o2List = send("GET", "/api/v1/auctions?role=TEAM_OWNER", tokenO2, "req-inv-l2", null);
        assertThat(o2List.statusCode()).isEqualTo(200);
        JsonNode o2Item = jsonMapper.readTree(o2List.body()).get("items").get(0);
        assertThat(o2Item.get("id").asText()).isEqualTo(auctionId);
        assertThat(o2Item.get("myRoles").toString()).isEqualTo("[\"TEAM_OWNER\"]");
        assertThat(o2Item.get("myTeam").get("ownerStatus").asText()).isEqualTo("REJECTED");
        assertThat(o2Item.get("canManage").asBoolean()).isFalse();
        assertThat(o2Item.has("actionItems")).isFalse();

        // Readiness for everyone; action items only for the auctioneer (m = 11, M = 15, R = 26, no players)
        JsonNode forA = jsonMapper.readTree(send("GET", "/api/v1/auctions/" + auctionId, tokenA, "req-inv-ga", null)
                .body());
        JsonNode readiness = forA.get("startReadiness");
        assertThat(readiness.get("teams").asInt()).isEqualTo(2);
        assertThat(readiness.get("players").asInt()).isZero();
        assertThat(readiness.get("minPlayersToStart").asInt()).isEqualTo(26);
        assertThat(readiness.get("ownersAccepted").asInt()).isEqualTo(1);
        assertThat(readiness.get("ownersPending").asInt()).isZero();
        assertThat(readiness.get("ownersRejected").asInt()).isEqualTo(1);
        assertThat(readiness.get("eligible").asBoolean()).isFalse();
        JsonNode items = forA.get("actionItems");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("code").asText()).isEqualTo("OWNERS_REJECTED");
        assertThat(items.get(0).get("count").asInt()).isEqualTo(1);
        assertThat(items.get(0).get("message").asText())
                .isEqualTo("1 team owner(s) declined: change the owner or remove the team");
        assertThat(items.get(1).get("code").asText()).isEqualTo("ADD_PLAYERS");
        assertThat(items.get(1).get("count").asInt()).isEqualTo(26);
        assertThat(items.get(1).get("message").asText()).isEqualTo("Add 26 more players");
        JsonNode forO1 = jsonMapper.readTree(send("GET", "/api/v1/auctions/" + auctionId, tokenO1, "req-inv-go",
                null).body());
        assertThat(forO1.get("startReadiness").get("ownersRejected").asInt()).isEqualTo(1);
        assertThat(forO1.has("actionItems")).isFalse();

        JsonNode aList = jsonMapper.readTree(send("GET", "/api/v1/auctions", tokenA, "req-inv-la", null).body());
        assertThat(aList.get("items").get(0).get("actionItems")).isEqualTo(forA.get("actionItems"));

        assertThat(output.getAll()).contains("team.owner.accepted").contains("team.owner.rejected");
    }

    private List<HttpResponse<String>> runConcurrently(
            Callable<HttpResponse<String>> first,
            Callable<HttpResponse<String>> second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<HttpResponse<String>> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return first.call();
            });
            Future<HttpResponse<String>> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return second.call();
            });
            ready.await();
            go.countDown();
            return List.of(f1.get(), f2.get());
        } finally {
            pool.shutdownNow();
        }
    }

    private UserFixture createUser(String firstName, String lastName) {
        String local = String.valueOf(PHONE_SEQ.getAndIncrement());
        String e164 = "+91" + local;
        Instant now = Instant.now();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                + "VALUES (:phone, :first, :last, :now, :now)")
                .param("phone", e164)
                .param("first", firstName)
                .param("last", lastName)
                .param("now", Timestamp.from(now))
                .update(keys, "id");
        return new UserFixture(keys.getKeyAs(Long.class), local);
    }

    private String createAuction(String token, String name) throws Exception {
        String start = Instant.now().plusSeconds(86_400).toString();
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token, "req-auction", """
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

    private static String masked(String localPhone) {
        return localPhone.substring(0, 2) + "******" + localPhone.substring(8);
    }

    private record UserFixture(long id, String localPhone) {
    }
}
