package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.internal.BulkJobRepository.Status;
import com.cricketauction.player.internal.BulkUploadService.PendingRow;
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
 * Developer component test for FEAT-005 on real PostgreSQL: upload and job reads, row errors, duplicates, linking,
 * the running-job refusals, the check order, the player cap at submission and per batch (BR-9a race), start-up
 * recovery of interrupted jobs and cleanup on auction delete. Batches are paced (test-only
 * {@code app.player.bulk.batch-delay-ms}) so a job can be seen RUNNING.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class BulkUploadComponentTest {

    private static final AtomicLong PHONE_SEQ = new AtomicLong(9773300001L);
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.player.bulk.batch-delay-ms", () -> "200");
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
    BulkUploadService service;

    @Autowired
    BulkJobRepository jobs;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void importsAValidFileAndReportsTheJob(CapturedOutput output) throws Exception {
        String token = token(createUser("Arjun"));
        String auctionId = createAuction(token, "Bulk Cup 1");
        long playersBefore = auction(token, auctionId).get("startReadiness").get("players").asLong();

        // AC-1
        HttpResponse<String> res = upload(token, auctionId, "req-b-ac1", "players.xlsx", BulkXlsx.of(
                List.of("firstName", "lastName", "role", "phone", "basePrice"),
                List.of("Rohit", "Sharma", "Batsman", 9773390001L, 2000),
                List.of("Jasprit", "Bumrah", "Bowler", "", 5000),
                List.of("Hardik", "Pandya", "All-rounder", "9773390002", 1000)));
        JsonNode started = json(res, 202);
        long jobId = started.get("jobId").asLong();
        assertThat(res.headers().firstValue("Location"))
                .hasValue("/api/v1/auctions/" + auctionId + "/players/bulk/" + jobId);
        assertThat(started.get("status").asText()).isIn("RUNNING", "COMPLETED");
        assertThat(started.get("auctionId").asText()).isEqualTo(auctionId);
        assertThat(started.get("fileName").asText()).isEqualTo("players.xlsx");

        JsonNode done = awaitFinished(token, auctionId, jobId);
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("totalRows").asInt()).isEqualTo(3);
        assertThat(done.get("importedRows").asInt()).isEqualTo(3);
        assertThat(done.get("failedRows").asInt()).isZero();
        assertThat(done.get("errors").isEmpty()).isTrue();
        assertThat(done.get("finishedAt").isNull()).isFalse();

        List<JsonNode> players = players(token, auctionId);
        assertThat(players).extracting(p -> p.get("firstName").asText()).containsExactly("Rohit", "Jasprit", "Hardik");
        JsonNode rohit = players.getFirst();
        assertThat(rohit.get("lastName").asText()).isEqualTo("Sharma");
        assertThat(rohit.get("role").asText()).isEqualTo("BATSMAN");
        assertThat(rohit.get("phone").asText()).isEqualTo("9773390001");
        assertThat(rohit.get("basePrice").asLong()).isEqualTo(2000);
        assertThat(rohit.get("status").asText()).isEqualTo("AVAILABLE");
        assertThat(rohit.get("photoUrl").isNull()).isTrue();
        assertThat(players.get(1).get("phone").isNull()).isTrue();
        assertThat(players.get(2).get("role").asText()).isEqualTo("ALL_ROUNDER");

        // AC-15: start readiness counts the imported players
        assertThat(auction(token, auctionId).get("startReadiness").get("players").asLong())
                .isEqualTo(playersBefore + 3);

        // FinalLog events; phones never logged (BR-12)
        assertThat(output.getOut().lines().filter(l -> l.contains("\"requestId\":\"req-b-ac1\"")))
                .anySatisfy(l -> assertThat(l).contains("\"name\":\"bulk-upload.started\""))
                .anySatisfy(l -> assertThat(l).contains("bulk-upload.finished jobId=" + jobId
                        + " imported=3 failed=0"));
        assertThat(output.getOut()).doesNotContain("9773390001").doesNotContain("9773390002");
    }

    @Test
    void skipsBadRowsAndReportsEachFailingField() throws Exception {
        String token = token(createUser("Bina"));
        String auctionId = createAuction(token, "Bulk Cup 2");

        // AC-2
        JsonNode done = uploadAndFinish(token, auctionId, "req-b-ac2", BulkXlsx.of(
                List.of("firstName", "role", "basePrice"),
                List.of("Two", "Batsman", 1000),
                List.of("", "Batsman", 1000),
                List.of("Four", "Bowler", 2000),
                List.of("Five", "Bowler", 0),
                List.of("Six", "Bowler", 2500),
                List.of("Seven", "Keeper", 1000),
                List.of("x".repeat(31), "Bowler", 1500)));
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("totalRows").asInt()).isEqualTo(7);
        assertThat(done.get("importedRows").asInt()).isEqualTo(2);
        assertThat(done.get("failedRows").asInt()).isEqualTo(5);
        assertThat(errors(done)).containsExactly("3:firstName", "5:basePrice", "6:basePrice", "7:role",
                "8:firstName", "8:basePrice");
        assertThat(done.get("errors").get(2).get("message").asText())
                .isEqualTo("must be a round number such as 1,000, 2,000 or 5,000");
        assertThat(fieldNames(done.get("errors").get(0))).containsExactly("field", "message", "row");
        assertThat(players(token, auctionId)).extracting(p -> p.get("firstName").asText())
                .containsExactly("Two", "Four");

        // AC-3: lenient header, blank rows skipped, role spellings
        List<List<?>> rows = new ArrayList<>();
        rows.add(List.of("BASEPRICE", "Role", "First Name"));
        String[] roles = {"Batsman", "bowler", "All-rounder", "all rounder", "  all_rounder  ", "Wicket-keeper",
                "wicket keeper", "WICKET_KEEPER", "allRounder", "Allrounder", "wicketkeeper", "Wicket-Keeper",
                "WK", "Keeper", "Batter", ""};
        for (int i = 0; i < roles.length; i++) {
            rows.add(List.of(1000, roles[i], "R" + i));
            if (i % 4 == 0) {
                rows.add(null);
            }
        }
        String auction3 = createAuction(token, "Bulk Cup 3");
        JsonNode roleJob = uploadAndFinish(token, auction3, "req-b-ac3", BulkXlsx.of(rows));
        assertThat(roleJob.get("totalRows").asInt()).isEqualTo(16);
        assertThat(roleJob.get("importedRows").asInt()).isEqualTo(12);
        assertThat(roleJob.get("errors").valueStream().map(e -> e.get("field").asText()).toList())
                .containsExactly("role", "role", "role", "role");
        List<JsonNode> imported = players(token, auction3);
        assertThat(imported).extracting(p -> p.get("role").asText()).containsExactly(
                "BATSMAN", "BOWLER", "ALL_ROUNDER", "ALL_ROUNDER", "ALL_ROUNDER", "WICKET_KEEPER",
                "WICKET_KEEPER", "WICKET_KEEPER", "ALL_ROUNDER", "ALL_ROUNDER", "WICKET_KEEPER", "WICKET_KEEPER");
        assertThat(imported).allSatisfy(p -> {
            assertThat(p.get("lastName").isNull()).isTrue();
            assertThat(p.get("phone").isNull()).isTrue();
        });
    }

    @Test
    void refusesNamesThatAreTrueFalseOrNumbers() throws Exception {
        String token = token(createUser("Gauri"));
        String auctionId = createAuction(token, "Bulk Cup 19");

        // AC-19
        JsonNode done = uploadAndFinish(token, auctionId, "req-b-ac19", BulkXlsx.of(
                List.of("firstName", "lastName", "role"),
                Arrays.asList("TRUE", null, "Batsman"),
                Arrays.asList("false", null, "Batsman"),
                Arrays.asList(12345, null, "Batsman"),
                Arrays.asList("007", null, "Batsman"),
                Arrays.asList("1,000", null, "Batsman"),
                List.of("Virat", "True", "Batsman"),
                List.of("Virat", 18, "Batsman"),
                List.of("Rohit2", "Sharma", "Batsman"),
                Arrays.asList("Trueman", "", "Batsman"),
                Arrays.asList(true, null, "Batsman")));
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("totalRows").asInt()).isEqualTo(10);
        assertThat(done.get("importedRows").asInt()).isEqualTo(2);
        assertThat(done.get("failedRows").asInt()).isEqualTo(8);
        assertThat(errors(done)).containsExactly("2:firstName", "3:firstName", "4:firstName", "5:firstName",
                "6:firstName", "7:lastName", "8:lastName", "11:firstName");
        assertThat(done.get("errors").valueStream().map(e -> e.get("message").asText()))
                .containsOnly("must be a name, not TRUE, FALSE, a number or an error value");
        assertThat(players(token, auctionId)).satisfiesExactly(
                p -> {
                    assertThat(p.get("firstName").asText()).isEqualTo("Rohit2");
                    assertThat(p.get("lastName").asText()).isEqualTo("Sharma");
                },
                p -> {
                    assertThat(p.get("firstName").asText()).isEqualTo("Trueman");
                    assertThat(p.get("lastName").isNull()).isTrue();
                });

        JsonNode leading = uploadAndFinish(token, auctionId, "req-b-ac19b", BulkXlsx.of(
                List.of("firstName", "lastName", "role"),
                Arrays.asList("2Pac", null, "Batsman"),
                List.of("Virat", "7Kohli", "Batsman"),
                Arrays.asList("Rohit2", null, "Batsman")));
        assertThat(leading.get("importedRows").asInt()).isEqualTo(1);
        assertThat(errors(leading)).containsExactly("2:firstName", "3:lastName");
        assertThat(leading.get("errors").valueStream().map(e -> e.get("message").asText()))
                .containsOnly("must not start with a number");
    }

    @Test
    void readsPhoneAndBasePriceCells() throws Exception {
        String token = token(createUser("Chetan"));
        String auctionId = createAuction(token, "Bulk Cup 4");

        // AC-4
        JsonNode phones = uploadAndFinish(token, auctionId, "req-b-ac4", BulkXlsx.of(
                List.of("firstName", "role", "phone"),
                List.of("Num", "Batsman", 9773391001L),
                List.of("Text", "Batsman", "9773391002"),
                Arrays.asList("Blank", "Batsman", null),
                List.of("Plus", "Batsman", "+91 98765 43210"),
                List.of("Eleven", "Batsman", "98765432101")));
        assertThat(errors(phones)).containsExactly("5:phone", "6:phone");
        assertThat(phones.get("errors").valueStream().map(e -> e.get("message").asText()))
                .allSatisfy(m -> assertThat(m).doesNotContainPattern("[0-9]"));
        assertThat(players(token, auctionId)).extracting(p -> p.get("phone").isNull() ? null : p.get("phone").asText())
                .containsExactly("9773391001", "9773391002", null);

        // AC-17
        String auction2 = createAuction(token, "Bulk Cup 5");
        JsonNode prices = uploadAndFinish(token, auction2, "req-b-ac17", BulkXlsx.of(
                List.of("firstName", "role", "basePrice"),
                Arrays.asList("Empty", "Batsman", null),
                List.of("Min", "Batsman", 1000),
                List.of("Budget", "Batsman", 100000),
                List.of("Below", "Batsman", 900),
                List.of("Above", "Batsman", 200000)));
        assertThat(errors(prices)).containsExactly("5:basePrice", "6:basePrice");
        assertThat(players(token, auction2)).extracting(p -> p.get("basePrice").isNull() ? null
                : p.get("basePrice").asLong()).containsExactly(null, 1000L, 100000L);

        JsonNode noColumn = uploadAndFinish(token, auction2, "req-b-ac17b", BulkXlsx.of(
                List.of("firstName", "role"), List.of("NoPrice1", "Bowler"), List.of("NoPrice2", "Bowler")));
        assertThat(noColumn.get("importedRows").asInt()).isEqualTo(2);
    }

    @Test
    void refusesDuplicatePhonesAndLinksRegisteredUsers() throws Exception {
        String token = token(createUser("Deepa"));
        long registered = createUser("Priya");
        String registeredPhone = phoneOf(registered);
        String auctionId = createAuction(token, "Bulk Cup 6");
        json(send("POST", "/api/v1/auctions/" + auctionId + "/players", token, "req-b-rohit",
                "{\"firstName\":\"Rohit\",\"lastName\":\"Sharma\",\"role\":\"BATSMAN\",\"phone\":\"9773392001\"}"),
                201);

        // AC-8, AC-9, AC-10
        JsonNode done = uploadAndFinish(token, auctionId, "req-b-ac8", BulkXlsx.of(
                List.of("firstName", "lastName", "role", "phone"),
                List.of("Rohit", "Sharma", "Batsman", "9773392001"),
                List.of("Rohit", "Sharma", "Batsman", ""),
                List.of("Rohit", "Sharma", "Batsman", "9773392002"),
                List.of("A", "One", "Bowler", "9773392003"),
                List.of("B", "Two", "Bowler", "9773392003"),
                List.of("Virat", "", "Batsman", registeredPhone)));
        assertThat(done.get("importedRows").asInt()).isEqualTo(4);
        assertThat(errors(done)).containsExactly("2:phone", "6:phone");
        assertThat(done.get("errors").get(0).get("message").asText())
                .isEqualTo("phone already used by another player in this auction");
        assertThat(players(token, auctionId)).extracting(p -> p.get("firstName").asText())
                .containsExactly("Rohit", "Rohit", "Rohit", "A", "Virat");

        assertThat(jdbc.sql("SELECT user_id FROM player_player WHERE phone = :phone")
                .param("phone", registeredPhone).query(Long.class).single()).isEqualTo(registered);
        assertThat(jdbc.sql("SELECT count(*) FROM player_player p JOIN auction_auction a ON a.id = p.auction_id "
                        + "WHERE a.public_id = :id AND p.user_id IS NOT NULL")
                .param("id", auctionId).query(Long.class).single()).isEqualTo(1L);
        JsonNode myAuction = json(send("GET", "/api/v1/auctions", token(registered), "req-b-ac10", null), 200)
                .get("items").valueStream().filter(a -> a.get("id").asText().equals(auctionId)).findFirst()
                .orElseThrow();
        assertThat(myAuction.get("myRoles").valueStream().map(JsonNode::asText)).contains("PLAYER");
    }

    @Test
    void refusesUploadsAndDeleteWhileAJobRuns() throws Exception {
        String token = token(createUser("Esha"));
        String auctionId = createAuction(token, "Bulk Cup 7");

        // AC-11, AC-12: 1,000 rows run in 10 paced batches
        JsonNode first = json(upload(token, auctionId, "req-b-ac11", "big.xlsx", BulkXlsx.validRows(1000)), 202);
        long firstId = first.get("jobId").asLong();
        assertThat(first.get("status").asText()).isEqualTo("RUNNING");
        assertThat(first.get("importedRows").isNull()).isTrue();

        assertError(upload(token, auctionId, "req-b-ac11b", "two.xlsx", BulkXlsx.validRows(1)), 409,
                "BULK_UPLOAD_IN_PROGRESS");
        assertError(send("DELETE", "/api/v1/auctions/" + auctionId, token, "req-b-ac12", null), 409,
                "BULK_UPLOAD_IN_PROGRESS");
        assertThat(jobCount(auctionId)).isEqualTo(1);

        // AC-7: exactly 1,000 rows import
        JsonNode done = awaitFinished(token, auctionId, firstId);
        assertThat(done.get("importedRows").asInt()).isEqualTo(1000);

        // AC-18 tail: the auction is full
        assertError(upload(token, auctionId, "req-b-full", "one.xlsx", BulkXlsx.validRows(1)), 409,
                "PLAYER_LIMIT_REACHED");

        assertThat(send("DELETE", "/api/v1/auctions/" + auctionId, token, "req-b-del", null).statusCode())
                .isEqualTo(204);
        assertThat(jobs.findById(firstId)).isEmpty();
    }

    @Test
    void allowsTheNextUploadOnceTheJobEnds() throws Exception {
        String token = token(createUser("Farah"));
        String auctionId = createAuction(token, "Bulk Cup 8");

        long firstId = json(upload(token, auctionId, "req-b-n1", "a.xlsx", BulkXlsx.validRows(2)), 202)
                .get("jobId").asLong();
        awaitFinished(token, auctionId, firstId);
        long secondId = json(upload(token, auctionId, "req-b-n2", "b.xlsx", BulkXlsx.validRows(2)), 202)
                .get("jobId").asLong();
        assertThat(awaitFinished(token, auctionId, secondId).get("importedRows").asInt()).isEqualTo(2);
    }

    @Test
    void checksAccessStateAndFileInTheStoryOrder() throws Exception {
        long ownerId = createUser("Gopal");
        String owner = token(ownerId);
        String other = token(createUser("Hema"));
        String auctionId = createAuction(owner, "Bulk Cup 9");
        String otherAuction = createAuction(owner, "Bulk Cup 10");
        byte[] valid = BulkXlsx.validRows(2);
        String bulk = "/api/v1/auctions/" + auctionId + "/players/bulk";

        // AC-16
        assertError(upload(null, auctionId, "req-c-1", "p.xlsx", valid), 401, "UNAUTHENTICATED");
        assertError(upload("abc.def.ghi", auctionId, "req-c-2", "p.xlsx", valid), 401, "UNAUTHENTICATED");
        assertError(send("GET", bulk + "/1", null, "req-c-3", null), 401, "UNAUTHENTICATED");
        // 403 FORBIDDEN without AUCTIONEER (BR-1)
        String noRole = token(ownerId, List.of());
        assertError(upload(noRole, auctionId, "req-c-4", "p.xlsx", valid), 403, "FORBIDDEN");
        assertError(send("GET", bulk + "/1", noRole, "req-c-5", null), 403, "FORBIDDEN");
        // AC-6: 415 and a missing part
        assertError(send("POST", bulk, owner, "req-c-6", "{}"), 415, "UNSUPPORTED_MEDIA_TYPE");
        HttpResponse<String> noPart = multipart(owner, bulk, "req-c-7", "other", "p.xlsx", valid);
        assertThat(json(noPart, 400).get("errorCode").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(noPart.body()).contains("\"field\":\"file\"");
        // AC-14, AC-13
        assertError(upload(owner, "Zz9Yy8Xx7Ww6", "req-c-8", "p.xlsx", valid), 404, "AUCTION_NOT_FOUND");
        assertError(upload(owner, "1", "req-c-9", "p.xlsx", valid), 404, "AUCTION_NOT_FOUND");
        assertError(upload(other, auctionId, "req-c-10", "p.xlsx", valid), 403, "NOT_AUCTION_OWNER");
        // AC-6, AC-5, AC-7
        assertError(upload(owner, auctionId, "req-c-11", "p.csv",
                "firstName,role\nA,Batsman\n".getBytes(StandardCharsets.UTF_8)), 400, "BULK_FILE_INVALID");
        assertError(upload(owner, auctionId, "req-c-12", "players.xlsx",
                "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8)), 400, "BULK_FILE_INVALID");
        assertError(upload(owner, auctionId, "req-c-13", "p.xlsx", Arrays.copyOf(valid, valid.length / 2)), 400,
                "BULK_FILE_INVALID");
        assertError(upload(owner, auctionId, "req-c-14", "p.xlsx",
                BulkXlsx.of(List.of("firstName", "First Name", "role"), List.of("A", "B", "Bowler"))), 400,
                "BULK_FILE_INVALID");
        assertError(upload(owner, auctionId, "req-c-15", "p.xlsx", BulkXlsx.of(List.of("firstName", "role"))),
                400, "BULK_FILE_INVALID");
        assertError(upload(owner, auctionId, "req-c-16", "p.xlsx", BulkXlsx.validRows(1001)), 400,
                "BULK_FILE_INVALID");
        byte[] over5Mb = Arrays.copyOf(valid, 5_242_881);
        assertError(upload(owner, auctionId, "req-c-17", "p.xlsx", over5Mb), 413, "BULK_FILE_TOO_LARGE");
        assertError(upload(owner, auctionId, "req-c-18", "p.xlsx", new byte[10_600_000]), 413,
                "BULK_FILE_TOO_LARGE");
        assertThat(jobCount(auctionId)).isZero();
        assertThat(players(owner, auctionId)).isEmpty();

        // Owner and state come before the file: a bad file to a LIVE auction is AUCTION_LOCKED
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :now WHERE public_id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", otherAuction).update();
        assertError(upload(owner, otherAuction, "req-c-19", "p.csv", "x".getBytes(StandardCharsets.UTF_8)), 409,
                "AUCTION_LOCKED");
        assertError(upload(other, otherAuction, "req-c-20", "p.xlsx", valid), 403, "NOT_AUCTION_OWNER");

        // Job reads: AC-13, AC-14 (allowed in every state)
        long jobId = json(upload(owner, auctionId, "req-c-21", "p.xlsx", valid), 202).get("jobId").asLong();
        awaitFinished(owner, auctionId, jobId);
        assertError(send("GET", bulk + "/" + jobId, other, "req-c-22", null), 403, "NOT_AUCTION_OWNER");
        assertError(send("GET", "/api/v1/auctions/Zz9Yy8Xx7Ww6/players/bulk/" + jobId, owner, "req-c-23", null),
                404, "AUCTION_NOT_FOUND");
        for (String bad : List.of("999999999", "abc", "0", "-1")) {
            assertError(send("GET", bulk + "/" + bad, owner, "req-c-24", null), 404, "JOB_NOT_FOUND");
        }
        assertError(send("GET", "/api/v1/auctions/" + otherAuction + "/players/bulk/" + jobId, owner, "req-c-25",
                null), 404, "JOB_NOT_FOUND");
    }

    @Test
    void refusesFilesThatWouldGoOverThePlayerCap() throws Exception {
        String token = token(createUser("Indra"));
        String auctionId = createAuction(token, "Bulk Cup 11");
        insertPlayers(auctionId, 995);

        // AC-18: 6 valid + 2 invalid -> 409, nothing created
        HttpResponse<String> refused = upload(token, auctionId, "req-d-1", "p.xlsx", mixed(6, 2));
        JsonNode problem = json(refused, 409);
        assertThat(problem.get("errorCode").asText()).isEqualTo("PLAYER_LIMIT_REACHED");
        assertThat(problem.get("currentPlayers").asInt()).isEqualTo(995);
        assertThat(problem.get("maxPlayers").asInt()).isEqualTo(1000);
        assertThat(jobCount(auctionId)).isZero();
        assertThat(playerCount(auctionId)).isEqualTo(995);

        // 5 valid + 3 invalid -> 202 and the auction reaches exactly 1,000
        long jobId = json(upload(token, auctionId, "req-d-2", "p.xlsx", mixed(5, 3)), 202).get("jobId").asLong();
        JsonNode done = awaitFinished(token, auctionId, jobId);
        assertThat(done.get("importedRows").asInt()).isEqualTo(5);
        assertThat(done.get("failedRows").asInt()).isEqualTo(3);
        assertThat(playerCount(auctionId)).isEqualTo(1000);
    }

    @Test
    void rowsThatNoLongerFitInABatchBecomeRowErrors() throws Exception {
        long ownerId = createUser("Jaya");
        String token = token(ownerId);
        String auctionId = createAuction(token, "Bulk Cup 12");
        long internalId = internalId(auctionId);
        insertPlayers(auctionId, 990);

        // BR-9a race (D-9): the job was accepted with 10 rows, then 5 single adds landed first
        List<PendingRow> pending = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            pending.add(new PendingRow(i + 2, new PlayerValidator.ValidPlayer("Late" + i, null, PlayerRole.BOWLER,
                    null, null)));
        }
        long jobId = jobs.insertRunning(internalId, "race.xlsx", 10, 0, "[]", Instant.now());
        insertPlayers(auctionId, 5);

        service.run(jobId, auctionId, ownerId, pending);

        JsonNode done = json(send("GET", "/api/v1/auctions/" + auctionId + "/players/bulk/" + jobId, token,
                "req-e-1", null), 200);
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("importedRows").asInt()).isEqualTo(5);
        assertThat(done.get("failedRows").asInt()).isEqualTo(5);
        assertThat(errors(done)).containsExactly("7:player", "8:player", "9:player", "10:player", "11:player");
        assertThat(done.get("errors").get(0).get("message").asText()).isEqualTo("player limit reached");
        assertThat(playerCount(auctionId)).isEqualTo(1000);
    }

    @Test
    void marksJobsLeftRunningByAStoppedAppFailedAtStartUp() throws Exception {
        String token = token(createUser("Kiran"));
        String auctionId = createAuction(token, "Bulk Cup 13");
        long internalId = internalId(auctionId);
        Instant now = Instant.now();
        long stale = jobs.insertRunning(internalId, null, 5, 0, "[]", now.minusSeconds(300));
        jobs.recordBatch(stale, 2, 1, "[{\"row\":4,\"field\":\"phone\",\"message\":\"m\"}]", now.minusSeconds(300));

        // A stale job does not block an upload, and is failed when the next upload comes
        assertThat(service.isRunning(internalId)).isFalse();
        service.failInterruptedJobs();

        JsonNode failed = json(send("GET", "/api/v1/auctions/" + auctionId + "/players/bulk/" + stale, token,
                "req-f-1", null), 200);
        assertThat(failed.get("status").asText()).isEqualTo("FAILED");
        assertThat(failed.get("importedRows").asInt()).isEqualTo(2);
        assertThat(failed.get("failedRows").asInt()).isEqualTo(1);
        assertThat(failed.get("finishedAt").isNull()).isFalse();

        // A job with a fresh heartbeat (another copy of the app) is left alone
        String auction2 = createAuction(token, "Bulk Cup 14");
        long fresh = jobs.insertRunning(internalId(auction2), null, 5, 0, "[]", now);
        service.failInterruptedJobs();
        assertThat(jobs.findById(fresh).orElseThrow().status()).isEqualTo(Status.RUNNING);
        jobs.finish(fresh, Status.FAILED, Instant.now());
    }

    // ---- helpers ----

    private static byte[] mixed(int valid, int invalid) {
        List<List<?>> rows = new ArrayList<>();
        rows.add(List.of("firstName", "role"));
        for (int i = 0; i < valid; i++) {
            rows.add(List.of("V" + i, "Batsman"));
        }
        for (int i = 0; i < invalid; i++) {
            rows.add(List.of("I" + i, "WK"));
        }
        return BulkXlsx.of(rows);
    }

    private JsonNode uploadAndFinish(String token, String auctionId, String requestId, byte[] file) throws Exception {
        long jobId = json(upload(token, auctionId, requestId, "players.xlsx", file), 202).get("jobId").asLong();
        return awaitFinished(token, auctionId, jobId);
    }

    private JsonNode awaitFinished(String token, String auctionId, long jobId) throws Exception {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (true) {
            JsonNode job = json(send("GET", "/api/v1/auctions/" + auctionId + "/players/bulk/" + jobId, token,
                    "req-poll", null), 200);
            if (!"RUNNING".equals(job.get("status").asText()) || System.nanoTime() > deadline) {
                return job;
            }
            Thread.sleep(100);
        }
    }

    private static List<String> errors(JsonNode job) {
        return job.get("errors").valueStream()
                .map(e -> e.get("row").asInt() + ":" + e.get("field").asText()).toList();
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>(node.propertyNames());
        names.sort(String::compareTo);
        return names;
    }

    private List<JsonNode> players(String token, String auctionId) throws Exception {
        return json(send("GET", "/api/v1/auctions/" + auctionId + "/players", token, "req-list", null), 200)
                .valueStream().toList();
    }

    private JsonNode auction(String token, String auctionId) throws Exception {
        return json(send("GET", "/api/v1/auctions/" + auctionId, token, "req-auction", null), 200);
    }

    private long internalId(String auctionId) {
        return jdbc.sql("SELECT id FROM auction_auction WHERE public_id = :id").param("id", auctionId)
                .query(Long.class).single();
    }

    private void insertPlayers(String auctionId, int count) {
        jdbc.sql("INSERT INTO player_player(auction_id, first_name, role, created_at, updated_at) "
                        + "SELECT :auctionId, 'Seed' || g, 'BATSMAN', now(), now() FROM generate_series(1, :count) g")
                .param("auctionId", internalId(auctionId))
                .param("count", count)
                .update();
    }

    private long playerCount(String auctionId) {
        return jdbc.sql("SELECT count(*) FROM player_player WHERE auction_id = :id")
                .param("id", internalId(auctionId)).query(Long.class).single();
    }

    private long jobCount(String auctionId) {
        return jdbc.sql("SELECT count(*) FROM player_bulk_job WHERE auction_id = :id")
                .param("id", internalId(auctionId)).query(Long.class).single();
    }

    private void assertError(HttpResponse<String> res, int status, String errorCode) {
        JsonNode body = json(res, status);
        assertThat(body.get("errorCode").asText()).as(res.body()).isEqualTo(errorCode);
        assertThat(body.has("jobId")).isFalse();
    }

    private JsonNode json(HttpResponse<String> res, int expectedStatus) {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(expectedStatus);
        return jsonMapper.readTree(res.body());
    }

    private HttpResponse<String> upload(String token, String auctionId, String requestId, String fileName,
                                        byte[] bytes) throws Exception {
        return multipart(token, "/api/v1/auctions/" + auctionId + "/players/bulk", requestId, "file", fileName,
                bytes);
    }

    private HttpResponse<String> multipart(String token, String path, String requestId, String part,
                                           String fileName, byte[] bytes) throws Exception {
        String boundary = "----BulkBoundary005";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + part + "\"; filename=\"" + fileName + "\"\r\n"
                + "Content-Type: " + XLSX + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String createAuction(String token, String name) throws Exception {
        String start = Instant.now().plusSeconds(86_400).toString();
        JsonNode auction = json(send("POST", "/api/v1/auctions", token, "req-b-auction", """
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
        return token(userId, List.of("AUCTIONEER"));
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

    private long createUser(String firstName) {
        Instant now = Instant.now();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "VALUES (:phone, :first, NULL, :now, :now)")
                .param("phone", "+91" + PHONE_SEQ.getAndIncrement())
                .param("first", firstName)
                .param("now", Timestamp.from(now))
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    private String phoneOf(long userId) {
        return jdbc.sql("SELECT phone_e164 FROM auth_user WHERE id = :id").param("id", userId)
                .query(String.class).single().substring(3);
    }
}
