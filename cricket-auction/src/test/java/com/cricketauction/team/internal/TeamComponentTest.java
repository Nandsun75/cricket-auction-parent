package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import com.cricketauction.team.TeamSummary;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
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
    TeamPurses teamPurses;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    BlobStorage blobStorage;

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

    @Test
    void logoUploadPublicReadReplaceValidationLocksAndDeleteCleanup(CapturedOutput output) throws Exception {
        UserFixture a = createUser("Logo", "Owner");
        UserFixture b = createUser("Other", "User");
        UserFixture o1 = createUser("Team", "One");
        UserFixture o2 = createUser("Team", "Two");
        String tokenA = token(a.id(), List.of("AUCTIONEER"));
        String tokenB = token(b.id(), List.of("AUCTIONEER"));
        String tokenO1 = token(o1.id(), List.of("AUCTIONEER"));
        String viewerToken = token(a.id(), List.of("VIEWER"));

        String auctionId = createAuction(tokenA, "Logo Cup");
        long internalAuctionId = jdbc.sql("SELECT id FROM auction_auction WHERE public_id = :pid")
                .param("pid", auctionId).query(Long.class).single();
        String teamsUrl = "/api/v1/auctions/" + auctionId + "/teams";

        long t1 = jsonMapper.readTree(send("POST", teamsUrl, tokenA, "req-lg-t1",
                "{\"name\":\"Hawks\",\"ownerPhone\":\"" + o1.localPhone() + "\"}").body()).get("id").asLong();
        long t2 = jsonMapper.readTree(send("POST", teamsUrl, tokenA, "req-lg-t2",
                "{\"name\":\"Kings\",\"ownerPhone\":\"" + o2.localPhone() + "\"}").body()).get("id").asLong();
        assertThat(send("POST", teamsUrl + "/" + t1 + "/accept", tokenO1, "req-lg-acc", null).statusCode())
                .isEqualTo(200);
        String logoPath1 = teamsUrl + "/" + t1 + "/logo";
        String logoPath2 = teamsUrl + "/" + t2 + "/logo";

        // GET before upload -> 404 LOGO_NOT_FOUND
        HttpResponse<byte[]> missing = sendBytes("GET", logoPath1, null, "req-lg-404", null, null);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(new String(missing.body(), StandardCharsets.UTF_8)).contains("\"errorCode\":\"LOGO_NOT_FOUND\"");

        // ROLE_VIEWER -> 403 FORBIDDEN (even with JSON body, before 415)
        HttpResponse<String> viewerForbidden = send("PUT", logoPath1, viewerToken, "req-lg-viewer", "{}");
        assertThat(viewerForbidden.statusCode()).isEqualTo(403);
        assertThat(viewerForbidden.body()).contains("\"errorCode\":\"FORBIDDEN\"");

        // JSON content type -> 415 UNSUPPORTED_MEDIA_TYPE; missing file -> 400 VALIDATION_FAILED field=file
        assertThat(send("PUT", logoPath1, tokenA, "req-lg-415", "{}").statusCode()).isEqualTo(415);
        HttpResponse<String> noFile = sendMultipartNoFile(logoPath1, tokenA, "req-lg-nofile");
        assertThat(noFile.statusCode()).isEqualTo(400);
        assertThat(noFile.body()).contains("\"errorCode\":\"VALIDATION_FAILED\"").contains("\"field\":\"file\"");

        // Upload valid JPEG for T1 (accepted at version 1) -> 200, version=1, owner.status=ACCEPTED
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 11, 22, 33, 44};
        HttpResponse<String> up1 = uploadLogo(logoPath1, tokenA, "req-lg-up1", "logo.jpg", "image/jpeg", jpeg);
        assertThat(up1.statusCode()).isEqualTo(200);
        JsonNode up1Json = jsonMapper.readTree(up1.body());
        assertThat(up1Json.get("logoUrl").asText()).isEqualTo(logoPath1);
        assertThat(up1Json.get("version").asLong()).isEqualTo(1L);
        assertThat(up1Json.get("owner").get("status").asText()).isEqualTo("ACCEPTED");

        String firstKey = jdbc.sql("SELECT logo_key FROM team_team WHERE id = :id")
                .param("id", t1).query(String.class).single();
        assertThat(blobStorage.get(firstKey)).isPresent();

        // Public GET -> 200, image/jpeg, same bytes; invalid token -> 401
        HttpResponse<byte[]> get1 = sendBytes("GET", logoPath1, null, "req-lg-get1", null, null);
        assertThat(get1.statusCode()).isEqualTo(200);
        assertThat(get1.headers().firstValue("Content-Type")).contains("image/jpeg");
        assertThat(get1.body()).isEqualTo(jpeg);
        assertThat(sendBytes("GET", logoPath1, "abc.def.ghi", "req-lg-badjwt", null, null).statusCode())
                .isEqualTo(401);

        // TeamDirectory exposes logoUrl across all lookup methods
        assertThat(teamDirectory.findById(internalAuctionId, t1)).get()
                .extracting(TeamSummary::logoUrl).isEqualTo(logoPath1);
        assertThat(teamDirectory.findByAuctionId(internalAuctionId))
                .extracting(TeamSummary::logoUrl).containsExactly(logoPath1, null);
        assertThat(teamDirectory.findByAuctionAndOwner(internalAuctionId, o1.id())).get()
                .extracting(TeamSummary::logoUrl).isEqualTo(logoPath1);
        assertThat(teamDirectory.findByIds(List.of(t1, t2)).get(t1).logoUrl()).isEqualTo(logoPath1);
        assertThat(teamDirectory.findAll(internalAuctionId))
                .containsOnlyKeys(t1, t2)
                .satisfies(all -> {
                    assertThat(all.get(t1).logoUrl()).isEqualTo(logoPath1);
                    assertThat(all.get(t2).logoUrl()).isNull();
                });

        // Failed uploads (B, O1, bad type, > 5MB, > 10MB multipart limit) leave old blob and logo unchanged
        assertThat(uploadLogo(logoPath1, tokenB, "req-lg-b", "logo.jpg", "image/jpeg", jpeg).statusCode())
                .isEqualTo(403);
        HttpResponse<String> o1Upload = uploadLogo(logoPath1, tokenO1, "req-lg-o1", "logo.jpg", "image/jpeg", jpeg);
        assertThat(o1Upload.statusCode()).isEqualTo(403);
        assertThat(o1Upload.body()).contains("\"errorCode\":\"NOT_AUCTION_OWNER\"");

        HttpResponse<String> pdfAsPng = uploadLogo(logoPath1, tokenA, "req-lg-pdf", "logo.png", "image/png",
                "%PDF-1.4".getBytes(StandardCharsets.UTF_8));
        assertThat(pdfAsPng.statusCode()).isEqualTo(400);
        assertThat(pdfAsPng.body()).contains("\"errorCode\":\"LOGO_INVALID_TYPE\"");

        byte[] over5Mb = new byte[5_242_881];
        over5Mb[0] = (byte) 0xFF;
        over5Mb[1] = (byte) 0xD8;
        over5Mb[2] = (byte) 0xFF;
        HttpResponse<String> overCap = uploadLogo(logoPath1, tokenA, "req-lg-5mb", "big.jpg", "image/jpeg", over5Mb);
        assertThat(overCap.statusCode()).isEqualTo(413);
        assertThat(overCap.body()).contains("\"errorCode\":\"LOGO_TOO_LARGE\"");

        byte[] over10Mb = new byte[10_600_000];
        over10Mb[0] = (byte) 0xFF;
        over10Mb[1] = (byte) 0xD8;
        over10Mb[2] = (byte) 0xFF;
        HttpResponse<String> overMultipart = uploadLogo(
                logoPath1, tokenA, "req-lg-10mb", "huge.jpg", "image/jpeg", over10Mb);
        assertThat(overMultipart.statusCode()).isEqualTo(413);
        assertThat(overMultipart.body()).contains("\"errorCode\":\"LOGO_TOO_LARGE\"");

        assertThat(blobStorage.get(firstKey)).isPresent();
        assertThat(sendBytes("GET", logoPath1, null, "req-lg-still1", null, null).body()).isEqualTo(jpeg);

        // Exact 5,242,880 byte JPEG succeeds, then replace with PNG named .jpg -> old blob deleted after commit
        byte[] exact5Mb = new byte[5_242_880];
        exact5Mb[0] = (byte) 0xFF;
        exact5Mb[1] = (byte) 0xD8;
        exact5Mb[2] = (byte) 0xFF;
        assertThat(uploadLogo(logoPath1, tokenA, "req-lg-eq5", "exact.jpg", "image/jpeg", exact5Mb).statusCode())
                .isEqualTo(200);
        assertThat(blobStorage.get(firstKey)).isEmpty();
        String secondKey = jdbc.sql("SELECT logo_key FROM team_team WHERE id = :id")
                .param("id", t1).query(String.class).single();

        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 55, 66};
        assertThat(uploadLogo(logoPath1, tokenA, "req-lg-png", "logo.jpg", "image/jpeg", png).statusCode())
                .isEqualTo(200);
        assertThat(blobStorage.get(secondKey)).isEmpty();
        String thirdKey = jdbc.sql("SELECT logo_key FROM team_team WHERE id = :id")
                .param("id", t1).query(String.class).single();
        HttpResponse<byte[]> getPng = sendBytes("GET", logoPath1, null, "req-lg-getpng", null, null);
        assertThat(getPng.statusCode()).isEqualTo(200);
        assertThat(getPng.headers().firstValue("Content-Type")).contains("image/png");
        assertThat(getPng.body()).isEqualTo(png);

        // Upload logo for T2, check DELETE .../logo -> 405
        assertThat(uploadLogo(logoPath2, tokenA, "req-lg-t2up", "t2.png", "image/png", png).statusCode())
                .isEqualTo(200);
        String t2Key = jdbc.sql("SELECT logo_key FROM team_team WHERE id = :id")
                .param("id", t2).query(String.class).single();
        assertThat(send("DELETE", logoPath1, tokenA, "req-lg-405", null).statusCode()).isEqualTo(405);

        // LIVE and COMPLETED -> 409 AUCTION_LOCKED on upload, GET still returns 200
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :now WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", internalAuctionId).update();
        HttpResponse<String> livePut = uploadLogo(logoPath1, tokenA, "req-lg-live", "l.jpg", "image/jpeg", jpeg);
        assertThat(livePut.statusCode()).isEqualTo(409);
        assertThat(livePut.body()).contains("\"errorCode\":\"AUCTION_LOCKED\"");
        assertThat(sendBytes("GET", logoPath1, null, "req-lg-live-get", null, null).statusCode()).isEqualTo(200);

        jdbc.sql("UPDATE auction_auction SET status = 'COMPLETED', completed_at = :now WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", internalAuctionId).update();
        HttpResponse<String> compPut = uploadLogo(logoPath1, tokenA, "req-lg-comp", "l.jpg", "image/jpeg", jpeg);
        assertThat(compPut.statusCode()).isEqualTo(409);
        assertThat(compPut.body()).contains("\"errorCode\":\"AUCTION_LOCKED\"");
        assertThat(sendBytes("GET", logoPath1, null, "req-lg-comp-get", null, null).statusCode()).isEqualTo(200);

        // Back to DRAFT: delete T1 removes T1's blob while T2's stays; delete auction removes T2's blob
        jdbc.sql("UPDATE auction_auction SET status = 'DRAFT', started_at = NULL, completed_at = NULL WHERE id = :id")
                .param("id", internalAuctionId).update();
        assertThat(send("DELETE", teamsUrl + "/" + t1, tokenA, "req-lg-delt1", null).statusCode()).isEqualTo(204);
        assertThat(blobStorage.get(thirdKey)).isEmpty();
        assertThat(blobStorage.get(t2Key)).isPresent();

        assertThat(send("DELETE", "/api/v1/auctions/" + auctionId, tokenA, "req-lg-delauc", null).statusCode())
                .isEqualTo(204);
        assertThat(blobStorage.get(t2Key)).isEmpty();

        // FinalLog recorded logo.upload without raw bytes
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-lg-up1") && l.contains("logo.upload"));
    }

    @Test
    void teamPurseVisibilityAcrossStatesLocksAndRecordPurchaseTransactionSemantics() throws Exception {
        UserFixture a = createUser("Purse", "Boss");
        UserFixture o1 = createUser("Purse", "One");
        UserFixture o2 = createUser("Purse", "Two");
        String tokenA = token(a.id(), List.of("AUCTIONEER"));
        String tokenO1 = token(o1.id(), List.of("AUCTIONEER"));
        String tokenO2 = token(o2.id(), List.of("AUCTIONEER"));

        String start = Instant.now().plusSeconds(86_400).toString();
        HttpResponse<String> auctionRes = send("POST", "/api/v1/auctions", tokenA, "req-purse-auc", """
                {
                  "name": "Purse Cup",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 100000,
                  "minPlayersPerTeam": 2,
                  "maxPlayersPerTeam": 3,
                  "minBid": 1000,
                  "bidIncrement": 500
                }
                """.formatted(start));
        assertThat(auctionRes.statusCode()).isEqualTo(201);
        String auctionId = jsonMapper.readTree(auctionRes.body()).get("id").asText();
        long internalAuctionId = jdbc.sql("SELECT id FROM auction_auction WHERE public_id = :pid")
                .param("pid", auctionId).query(Long.class).single();
        String teamsUrl = "/api/v1/auctions/" + auctionId + "/teams";

        long t1 = jsonMapper.readTree(send("POST", teamsUrl, tokenA, "req-p-t1",
                "{\"name\":\"Hawks\",\"ownerPhone\":\"" + o1.localPhone() + "\"}").body()).get("id").asLong();
        long t2 = jsonMapper.readTree(send("POST", teamsUrl, tokenA, "req-p-t2",
                "{\"name\":\"Kings\",\"ownerPhone\":\"" + o2.localPhone() + "\"}").body()).get("id").asLong();
        assertThat(send("POST", teamsUrl + "/" + t1 + "/accept", tokenO1, "req-p-acc1", null).statusCode())
                .isEqualTo(200);
        assertThat(send("POST", teamsUrl + "/" + t2 + "/accept", tokenO2, "req-p-acc2", null).statusCode())
                .isEqualTo(200);

        List<String> suffixes = List.of("One", "Two", "Three", "Four", "Five");
        for (int i = 0; i < suffixes.size(); i++) {
            assertThat(send("POST", "/api/v1/auctions/" + auctionId + "/players", tokenA, "req-p-pl" + i,
                    "{\"firstName\":\"Player\",\"lastName\":\"" + suffixes.get(i) + "\",\"role\":\"BATSMAN\"}")
                    .statusCode()).isEqualTo(201);
        }

        // AC-1: DRAFT omits purse key completely
        JsonNode draftList = jsonMapper.readTree(send("GET", teamsUrl, null, "req-p-draft-l", null).body());
        assertThat(draftList.get(0).has("purse")).isFalse();
        JsonNode draftGet = jsonMapper.readTree(send("GET", teamsUrl + "/" + t1, null, "req-p-draft-g", null).body());
        assertThat(draftGet.has("purse")).isFalse();

        // Start auction -> LIVE
        assertThat(send("POST", "/api/v1/auctions/" + auctionId + "/start", tokenA, "req-p-start", null).statusCode())
                .isEqualTo(200);

        // AC-2: LIVE anonymous GET shows purse without maxBid/canBid
        JsonNode liveList = jsonMapper.readTree(send("GET", teamsUrl, null, "req-p-live-l", null).body());
        assertThat(liveList).hasSize(2);
        for (JsonNode teamNode : liveList) {
            JsonNode purse = teamNode.get("purse");
            assertThat(purse).isNotNull();
            assertThat(purse.get("budget").asLong()).isEqualTo(100_000L);
            assertThat(purse.get("spent").asLong()).isZero();
            assertThat(purse.get("remaining").asLong()).isEqualTo(100_000L);
            assertThat(purse.get("squadSize").asInt()).isZero();
            assertThat(purse.get("maxPlayers").asInt()).isEqualTo(3);
            assertThat(purse.has("maxBid")).isFalse();
            assertThat(purse.has("canBid")).isFalse();
        }
        JsonNode liveGet = jsonMapper.readTree(send("GET", teamsUrl + "/" + t1, null, "req-p-live-g", null).body());
        assertThat(liveGet.get("purse")).isEqualTo(liveList.get(0).get("purse"));

        // AC-4: team writes while LIVE return 409 AUCTION_LOCKED and leave purse unchanged
        HttpResponse<String> lockedPut = send("PUT", teamsUrl + "/" + t1, tokenA, "req-p-lock",
                "{\"name\":\"Renamed\",\"ownerPhone\":\"" + o1.localPhone() + "\",\"version\":1}");
        assertThat(lockedPut.statusCode()).isEqualTo(409);
        assertThat(lockedPut.body()).contains("\"errorCode\":\"AUCTION_LOCKED\"");
        assertThat(jsonMapper.readTree(send("GET", teamsUrl + "/" + t1, null, "req-p-after-lock", null).body())
                .get("purse")).isEqualTo(liveGet.get("purse"));

        // BR-3: recordPurchase requires an active transaction (PROPAGATION_MANDATORY)
        assertThatThrownBy(() -> teamPurses.recordPurchase(internalAuctionId, t1, 10_000L))
                .isInstanceOf(IllegalTransactionStateException.class);

        // BR-3: recordPurchase commits within caller transaction, increments version + updated_at
        Instant beforePurchase = jdbc.sql("SELECT updated_at FROM team_team WHERE id = :id")
                .param("id", t1).query(Timestamp.class).single().toInstant();
        long versionBefore = jdbc.sql("SELECT version FROM team_team WHERE id = :id")
                .param("id", t1).query(Long.class).single();

        TeamPurse after1 = transactionTemplate.execute(
                status -> teamPurses.recordPurchase(internalAuctionId, t1, 60_000L));
        assertThat(after1).isEqualTo(new TeamPurse(100_000L, 60_000L, 40_000L, 1, 3));
        long versionAfter = jdbc.sql("SELECT version FROM team_team WHERE id = :id")
                .param("id", t1).query(Long.class).single();
        Instant updatedAfter = jdbc.sql("SELECT updated_at FROM team_team WHERE id = :id")
                .param("id", t1).query(Timestamp.class).single().toInstant();
        assertThat(versionAfter).isEqualTo(versionBefore + 1);
        assertThat(updatedAfter).isAfterOrEqualTo(beforePurchase);

        // BR-3: over-budget throws catchable PurseCheckFailedException and rolls back caller transaction
        assertThatThrownBy(() -> transactionTemplate.execute(status -> {
            jdbc.sql("UPDATE team_team SET name = 'Should Rollback' WHERE id = :id").param("id", t2).update();
            return teamPurses.recordPurchase(internalAuctionId, t1, 40_001L);
        })).isInstanceOf(PurseCheckFailedException.class)
                .satisfies(e -> {
                    PurseCheckFailedException ex = (PurseCheckFailedException) e;
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.errorCode()).isEqualTo("PURSE_CHECK_FAILED");
                });
        assertThat(jdbc.sql("SELECT name FROM team_team WHERE id = :id").param("id", t2).query(String.class).single())
                .isEqualTo("Kings");

        // Reach maxPlayers=3 with 2 more small purchases, then 4th purchase is refused even within budget
        transactionTemplate.execute(status -> teamPurses.recordPurchase(internalAuctionId, t1, 10_000L));
        transactionTemplate.execute(status -> teamPurses.recordPurchase(internalAuctionId, t1, 10_000L));
        assertThatThrownBy(() -> transactionTemplate.execute(
                status -> teamPurses.recordPurchase(internalAuctionId, t1, 1_000L)))
                .isInstanceOf(PurseCheckFailedException.class)
                .extracting("errorCode").isEqualTo("PURSE_CHECK_FAILED");

        // BR-5: pursesOf returns teams in creation order (id ASC) with updated remaining/squadSize
        List<TeamPurseSummary> summaries = teamPurses.pursesOf(internalAuctionId);
        assertThat(summaries).containsExactly(
                new TeamPurseSummary(t1, "Hawks", null, o1.id(), 20_000L, 3, 3),
                new TeamPurseSummary(t2, "Kings", null, o2.id(), 100_000L, 0, 3));

        // AC-3: complete auction -> COMPLETED still exposes purse
        assertThat(send("POST", "/api/v1/auctions/" + auctionId + "/complete", tokenA, "req-p-comp", null).statusCode())
                .isEqualTo(200);
        JsonNode compList = jsonMapper.readTree(send("GET", teamsUrl, null, "req-p-comp-l", null).body());
        assertThat(compList.get(0).get("purse").get("spent").asLong()).isEqualTo(80_000L);
        assertThat(compList.get(0).get("purse").get("remaining").asLong()).isEqualTo(20_000L);
        assertThat(compList.get(0).get("purse").get("squadSize").asInt()).isEqualTo(3);
        assertThat(compList.get(1).get("purse").get("remaining").asLong()).isEqualTo(100_000L);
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

    private HttpResponse<String> uploadLogo(
            String path, String token, String requestId, String filename, String contentType, byte[] bytes)
            throws Exception {
        String boundary = "----TeamLogoBoundary123";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpResponse<byte[]> raw = sendBytes(
                "PUT", path, token, requestId, out.toByteArray(), "multipart/form-data; boundary=" + boundary);
        return new StringResponseWrapper(raw);
    }

    private HttpResponse<String> sendMultipartNoFile(String path, String token, String requestId) throws Exception {
        String boundary = "----TeamLogoBoundaryEmpty";
        byte[] body = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"other\"\r\n\r\nvalue\r\n"
                + "--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        HttpResponse<byte[]> raw = sendBytes(
                "PUT", path, token, requestId, body, "multipart/form-data; boundary=" + boundary);
        return new StringResponseWrapper(raw);
    }

    private HttpResponse<String> send(String method, String path, String bearerToken, String requestId, String json)
            throws Exception {
        byte[] body = json == null ? null : json.getBytes(StandardCharsets.UTF_8);
        String ct = json == null ? null : "application/json";
        return new StringResponseWrapper(sendBytes(method, path, bearerToken, requestId, body, ct));
    }

    private HttpResponse<byte[]> sendBytes(
            String method, String path, String bearerToken, String requestId, byte[] body, String contentType)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId);
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private record StringResponseWrapper(HttpResponse<byte[]> delegate) implements HttpResponse<String> {
        @Override
        public int statusCode() {
            return delegate.statusCode();
        }

        @Override
        public HttpRequest request() {
            return delegate.request();
        }

        @Override
        public java.util.Optional<HttpResponse<String>> previousResponse() {
            return java.util.Optional.empty();
        }

        @Override
        public java.net.http.HttpHeaders headers() {
            return delegate.headers();
        }

        @Override
        public String body() {
            return new String(delegate.body(), StandardCharsets.UTF_8);
        }

        @Override
        public java.util.Optional<javax.net.ssl.SSLSession> sslSession() {
            return delegate.sslSession();
        }

        @Override
        public URI uri() {
            return delegate.uri();
        }

        @Override
        public HttpClient.Version version() {
            return delegate.version();
        }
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
