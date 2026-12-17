package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.player.PlayerStatusCounts;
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
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;

/**
 * Developer component test for FEAT-004 on real PostgreSQL:
 * full CRUD + photo lifecycle, phone owner-only visibility, unique phone + concurrency,
 * LIVE/COMPLETED/IN_BIDDING/SOLD/UNSOLD locks, check order, auction delete cleanup,
 * FEAT-002 AC-22 basePrice range check, PlayerCountProvider, PlayerLots, and final_log masking.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PlayerComponentTest {

    private static final Pattern STRING_ID = Pattern.compile("\"id\":\"([A-Za-z0-9]{12})\"");
    private static final Pattern NUMERIC_ID = Pattern.compile("\"id\":([0-9]+)");

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    BlobStorage blobStorage;

    @Autowired
    PlayerLots playerLots;

    @Autowired
    PlayerCountProvider playerCounts;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void crudPhotoPublicReadsDeletionAndFinalLogMasking(CapturedOutput output) throws Exception {
        String tokenA = token(8001L, List.of("AUCTIONEER"));
        String tokenB = token(8002L, List.of("AUCTIONEER"));
        String auctionId = createAuction(tokenA, "Player Cup", 1_000L, 100_000L);

        // Create player (valid)
        HttpResponse<String> created = sendJson("POST", "/api/v1/auctions/" + auctionId + "/players",
                tokenA, "req-p-create", """
                        {
                          "firstName": "  Rohit  ",
                          "lastName": "Sharma",
                          "role": "BATSMAN",
                          "phone": "9876543210",
                          "basePrice": 2000,
                          "status": "SOLD",
                          "id": 999,
                          "photoUrl": "ignored"
                        }
                        """);
        assertThat(created.statusCode()).isEqualTo(201);
        long p1 = extractNumericId(created.body());
        assertThat(created.headers().firstValue("Location"))
                .contains("/api/v1/auctions/" + auctionId + "/players/" + p1);
        assertThat(created.body())
                .contains("\"firstName\":\"Rohit\"")
                .contains("\"phone\":\"9876543210\"")
                .contains("\"status\":\"AVAILABLE\"")
                .contains("\"photoUrl\":null")
                .contains("\"version\":0");

        // Owner sees phone; anonymous and user B do NOT have "phone" key
        HttpResponse<String> getAnon = sendJson("GET",
                "/api/v1/auctions/" + auctionId + "/players/" + p1, null, "req-p-anon", null);
        assertThat(getAnon.statusCode()).isEqualTo(200);
        assertThat(getAnon.body()).doesNotContain("\"phone\"");

        HttpResponse<String> getOther = sendJson("GET",
                "/api/v1/auctions/" + auctionId + "/players", tokenB, "req-p-other", null);
        assertThat(getOther.statusCode()).isEqualTo(200);
        assertThat(getOther.body()).doesNotContain("\"phone\"");

        // Non-owner write -> 403 NOT_AUCTION_OWNER
        HttpResponse<String> forbiddenEdit = sendJson("PUT",
                "/api/v1/auctions/" + auctionId + "/players/" + p1, tokenB, "req-p-403", """
                        {"firstName":"X","role":"BATSMAN","version":0}
                        """);
        assertThat(forbiddenEdit.statusCode()).isEqualTo(403);
        assertThat(forbiddenEdit.body()).contains("\"errorCode\":\"NOT_AUCTION_OWNER\"");

        // Photo GET before upload -> 404 PHOTO_NOT_FOUND
        HttpResponse<byte[]> missingPhoto = sendBytes("GET",
                "/api/v1/auctions/" + auctionId + "/players/" + p1 + "/photo", null, null, null);
        assertThat(missingPhoto.statusCode()).isEqualTo(404);
        assertThat(new String(missingPhoto.body(), StandardCharsets.UTF_8))
                .contains("\"errorCode\":\"PHOTO_NOT_FOUND\"");

        // Upload JPEG -> 200, version unchanged (0), GET returns JPEG
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 10, 20, 30};
        HttpResponse<String> uploaded = uploadPhoto(auctionId, p1, tokenA, "req-photo-1", "p.jpg", "image/jpeg", jpeg);
        assertThat(uploaded.statusCode()).isEqualTo(200);
        assertThat(uploaded.body())
                .contains("\"photoUrl\":\"/api/v1/auctions/" + auctionId + "/players/" + p1 + "/photo\"")
                .contains("\"version\":0");

        HttpResponse<byte[]> fetchedJpeg = sendBytes("GET",
                "/api/v1/auctions/" + auctionId + "/players/" + p1 + "/photo", null, null, null);
        assertThat(fetchedJpeg.statusCode()).isEqualTo(200);
        assertThat(fetchedJpeg.headers().firstValue("Content-Type")).contains("image/jpeg");
        assertThat(fetchedJpeg.body()).isEqualTo(jpeg);

        String firstPhotoKey = jdbc.sql("SELECT photo_key FROM player_player WHERE id = :id")
                .param("id", p1).query(String.class).single();
        assertThat(blobStorage.get(firstPhotoKey)).isPresent();

        // Invalid photo (PDF renamed .jpg) and > 5 MB rejected, keeping JPEG intact
        HttpResponse<String> badType = uploadPhoto(auctionId, p1, tokenA, "req-photo-bad",
                "fake.jpg", "image/jpeg", "%PDF-1.4".getBytes(StandardCharsets.UTF_8));
        assertThat(badType.statusCode()).isEqualTo(400);
        assertThat(badType.body()).contains("\"errorCode\":\"PHOTO_INVALID_TYPE\"");

        byte[] over5Mb = new byte[5_242_881];
        over5Mb[0] = (byte) 0xFF;
        over5Mb[1] = (byte) 0xD8;
        over5Mb[2] = (byte) 0xFF;
        HttpResponse<String> tooLarge = uploadPhoto(auctionId, p1, tokenA, "req-photo-big",
                "big.jpg", "image/jpeg", over5Mb);
        assertThat(tooLarge.statusCode()).isEqualTo(413);
        assertThat(tooLarge.body()).contains("\"errorCode\":\"PHOTO_TOO_LARGE\"");

        // Payload > 10 MB multipart max-file-size also maps to 413 PHOTO_TOO_LARGE
        byte[] over10Mb = new byte[10_600_000];
        over10Mb[0] = (byte) 0xFF;
        over10Mb[1] = (byte) 0xD8;
        over10Mb[2] = (byte) 0xFF;
        HttpResponse<String> overMultipartLimit = uploadPhoto(auctionId, p1, tokenA, "req-photo-10mb",
                "huge.jpg", "image/jpeg", over10Mb);
        assertThat(overMultipartLimit.statusCode()).isEqualTo(413);
        assertThat(overMultipartLimit.body()).contains("\"errorCode\":\"PHOTO_TOO_LARGE\"");

        // Replace with PNG -> deletes old blob after commit
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 7, 8};
        HttpResponse<String> replaced = uploadPhoto(auctionId, p1, tokenA, "req-photo-2", "p.png", "image/png", png);
        assertThat(replaced.statusCode()).isEqualTo(200);
        assertThat(blobStorage.get(firstPhotoKey)).isEmpty();
        String secondPhotoKey = jdbc.sql("SELECT photo_key FROM player_player WHERE id = :id")
                .param("id", p1).query(String.class).single();

        HttpResponse<byte[]> fetchedPng = sendBytes("GET",
                "/api/v1/auctions/" + auctionId + "/players/" + p1 + "/photo", null, null, null);
        assertThat(fetchedPng.statusCode()).isEqualTo(200);
        assertThat(fetchedPng.headers().firstValue("Content-Type")).contains("image/png");
        assertThat(fetchedPng.body()).isEqualTo(png);

        // Edit player clears optional fields and bumps version
        HttpResponse<String> edited = sendJson("PUT", "/api/v1/auctions/" + auctionId + "/players/" + p1,
                tokenA, "req-p-edit", """
                        {"firstName":"Rohit","role":"ALL_ROUNDER","version":0}
                        """);
        assertThat(edited.statusCode()).isEqualTo(200);
        assertThat(edited.body())
                .contains("\"phone\":null")
                .contains("\"lastName\":null")
                .contains("\"basePrice\":null")
                .contains("\"version\":1");

        // Deleting auction cleans up players & photos in BlobStorage
        HttpResponse<String> delAuction = sendJson("DELETE", "/api/v1/auctions/" + auctionId,
                tokenA, "req-a-del", null);
        assertThat(delAuction.statusCode()).isEqualTo(204);
        assertThat(blobStorage.get(secondPhotoKey)).isEmpty();

        HttpResponse<String> afterDel = sendJson("GET",
                "/api/v1/auctions/" + auctionId + "/players", null, "req-p-after-del", null);
        assertThat(afterDel.statusCode()).isEqualTo(404);
        assertThat(afterDel.body()).contains("\"errorCode\":\"AUCTION_NOT_FOUND\"");

        // final_log masks phone and records blob photo.upload
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs)
                .anyMatch(l -> l.contains("req-p-create") && l.contains("\\\"phone\\\":\\\"****\\\"")
                        && !l.contains("9876543210"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-photo-1") && l.contains("photo.upload"));
    }

    @Test
    void refusesNamesThatAreNotNamesOnAddAndEdit() throws Exception {
        String tokenA = token(8011L, List.of("AUCTIONEER"));
        String auction = createAuction(tokenA, "Name Cup", 1_000L, 100_000L);
        String players = "/api/v1/auctions/" + auction + "/players";

        // AC-23
        for (String bad : List.of("TRUE", "false", "12345", "007", "1,000")) {
            HttpResponse<String> res = sendJson("POST", players, tokenA, "req-nm-f", """
                    {"firstName":"%s","role":"BATSMAN"}""".formatted(bad));
            assertThat(res.statusCode()).isEqualTo(400);
            assertThat(res.body()).contains("\"field\":\"firstName\"")
                    .contains("\"message\":\"must be a name, not TRUE, FALSE, a number or an error value\"");
        }
        for (String bad : List.of("True", "18")) {
            HttpResponse<String> res = sendJson("POST", players, tokenA, "req-nm-l", """
                    {"firstName":"Virat","lastName":"%s","role":"BATSMAN"}""".formatted(bad));
            assertThat(res.statusCode()).isEqualTo(400);
            assertThat(res.body()).contains("\"field\":\"lastName\"");
        }
        HttpResponse<String> starts = sendJson("POST", players, tokenA, "req-nm-s", """
                {"firstName":"2Pac","lastName":"7Kohli","role":"BATSMAN"}""");
        assertThat(starts.statusCode()).isEqualTo(400);
        assertThat(starts.body()).contains("\"field\":\"firstName\"").contains("\"field\":\"lastName\"");
        assertThat(starts.body().split("must not start with a number", -1)).hasSize(3);
        assertThat(sendJson("GET", players, tokenA, "req-nm-g0", null).body()).isEqualTo("[]");

        assertThat(sendJson("POST", players, tokenA, "req-nm-ok1", """
                {"firstName":"Trueman","role":"BATSMAN"}""").statusCode()).isEqualTo(201);
        HttpResponse<String> rohit = sendJson("POST", players, tokenA, "req-nm-ok2", """
                {"firstName":"Rohit2","role":"BATSMAN"}""");
        assertThat(rohit.statusCode()).isEqualTo(201);
        long p1 = extractNumericId(rohit.body());

        for (String bad : List.of("FALSE", "2Pac")) {
            assertThat(sendJson("PUT", players + "/" + p1, tokenA, "req-nm-put", """
                    {"firstName":"%s","role":"BATSMAN","version":0}""".formatted(bad)).statusCode())
                    .isEqualTo(400);
        }
        assertThat(sendJson("GET", players + "/" + p1, tokenA, "req-nm-g1", null).body())
                .contains("\"firstName\":\"Rohit2\"").contains("\"version\":0");
    }

    @Test
    void enforcesUniquePhonePerAuctionAndConcurrentAdds() throws Exception {
        String tokenA = token(8003L, List.of("AUCTIONEER"));
        String auction1 = createAuction(tokenA, "Phone Cup 1", 1_000L, 100_000L);
        String auction2 = createAuction(tokenA, "Phone Cup 2", 1_000L, 100_000L);

        // Two players with same name and no phone -> both 201
        assertThat(sendJson("POST", "/api/v1/auctions/" + auction1 + "/players", tokenA, "req-dup-n1", """
                {"firstName":"Rohit","lastName":"Sharma","role":"BATSMAN"}""").statusCode()).isEqualTo(201);
        assertThat(sendJson("POST", "/api/v1/auctions/" + auction1 + "/players", tokenA, "req-dup-n2", """
                {"firstName":"Rohit","lastName":"Sharma","role":"BATSMAN"}""").statusCode()).isEqualTo(201);

        // Same phone in auction1 -> 409 PLAYER_ALREADY_IN_AUCTION; in auction2 -> 201
        HttpResponse<String> p1Res = sendJson("POST", "/api/v1/auctions/" + auction1 + "/players",
                tokenA, "req-ph-1", """
                        {"firstName":"A","role":"BATSMAN","phone":"9876543210"}""");
        assertThat(p1Res.statusCode()).isEqualTo(201);
        long p1 = extractNumericId(p1Res.body());

        HttpResponse<String> dupPhone = sendJson("POST", "/api/v1/auctions/" + auction1 + "/players",
                tokenA, "req-ph-dup", """
                        {"firstName":"B","role":"BOWLER","phone":"9876543210"}""");
        assertThat(dupPhone.statusCode()).isEqualTo(409);
        assertThat(dupPhone.body()).contains("\"errorCode\":\"PLAYER_ALREADY_IN_AUCTION\"");

        assertThat(sendJson("POST", "/api/v1/auctions/" + auction2 + "/players", tokenA, "req-ph-a2", """
                {"firstName":"B","role":"BOWLER","phone":"9876543210"}""").statusCode()).isEqualTo(201);

        // Clear p1's phone -> frees 9876543210
        assertThat(sendJson("PUT", "/api/v1/auctions/" + auction1 + "/players/" + p1, tokenA, "req-ph-clr", """
                {"firstName":"A","role":"BATSMAN","version":0}""").statusCode()).isEqualTo(200);
        assertThat(sendJson("POST", "/api/v1/auctions/" + auction1 + "/players", tokenA, "req-ph-free", """
                {"firstName":"B","role":"BOWLER","phone":"9876543210"}""").statusCode()).isEqualTo(201);

        // Concurrent adds with same phone -> 1x 201, 1x 409 PLAYER_ALREADY_IN_AUCTION
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> c1 = () -> {
                ready.countDown();
                go.await();
                return sendJson("POST", "/api/v1/auctions/" + auction1 + "/players", tokenA, "req-race-p1", """
                        {"firstName":"Race1","role":"BATSMAN","phone":"9000000001"}""").statusCode();
            };
            Callable<Integer> c2 = () -> {
                ready.countDown();
                go.await();
                return sendJson("POST", "/api/v1/auctions/" + auction1 + "/players", tokenA, "req-race-p2", """
                        {"firstName":"Race2","role":"BATSMAN","phone":"9000000001"}""").statusCode();
            };
            Future<Integer> f1 = pool.submit(c1);
            Future<Integer> f2 = pool.submit(c2);
            ready.await();
            go.countDown();
            assertThat(List.of(f1.get(), f2.get())).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void enforcesLiveStateInBiddingLockedSoldFilterCheckOrderAndAuctionPriceRange() throws Exception {
        String tokenA = token(8004L, List.of("AUCTIONEER"));
        String auctionPublicId = createAuction(tokenA, "Live & Range Cup", 1_000L, 100_000L);
        long internalAuctionId = jdbc.sql("SELECT id FROM auction_auction WHERE public_id = :pid")
                .param("pid", auctionPublicId).query(Long.class).single();

        long p1 = extractNumericId(sendJson("POST", "/api/v1/auctions/" + auctionPublicId + "/players",
                tokenA, "req-r-1", """
                        {"firstName":"P1","role":"BATSMAN","basePrice":2000}""").body());
        long p2 = extractNumericId(sendJson("POST", "/api/v1/auctions/" + auctionPublicId + "/players",
                tokenA, "req-r-2", """
                        {"firstName":"P2","role":"BOWLER","basePrice":80000}""").body());
        long p3 = extractNumericId(sendJson("POST", "/api/v1/auctions/" + auctionPublicId + "/players",
                tokenA, "req-r-3", """
                        {"firstName":"P3","role":"ALL_ROUNDER"}""").body());

        // AC-22: PUT /api/v1/auctions/{id} checks basePriceViolations -> 409 PLAYER_PRICES_OUT_OF_RANGE
        HttpResponse<String> oor = sendJson("PUT", "/api/v1/auctions/" + auctionPublicId, tokenA, "req-ac22-oor", """
                {
                  "name": "Live & Range Cup",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": 70000,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": 3000,
                  "bidIncrement": 500,
                  "version": 0
                }
                """.formatted(Instant.now().plusSeconds(86_400)));
        assertThat(oor.statusCode()).isEqualTo(409);
        assertThat(oor.body())
                .contains("\"errorCode\":\"PLAYER_PRICES_OUT_OF_RANGE\"")
                .contains("\"playersBelowMinBid\":1")
                .contains("\"playersAboveBudget\":1");

        // Equal to P1 (2,000) succeeds
        HttpResponse<String> minBidEq = sendJson("PUT", "/api/v1/auctions/" + auctionPublicId,
                tokenA, "req-ac22-eq", """
                        {
                          "name": "Live & Range Cup",
                          "scheduledStartAt": "%s",
                          "budgetPerTeam": 100000,
                          "minPlayersPerTeam": 11,
                          "maxPlayersPerTeam": 15,
                          "minBid": 2000,
                          "bidIncrement": 500,
                          "version": 0
                        }
                        """.formatted(Instant.now().plusSeconds(86_400)));
        assertThat(minBidEq.statusCode()).isEqualTo(200);

        // Transition auction to LIVE
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :now WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", internalAuctionId).update();

        // LIVE allows adding AVAILABLE player
        long p4 = extractNumericId(sendJson("POST", "/api/v1/auctions/" + auctionPublicId + "/players",
                tokenA, "req-live-add", """
                        {"firstName":"P4","role":"WICKET_KEEPER","basePrice":2000}""").body());

        // Check order on PUT: basePrice out of range -> 400 VALIDATION_FAILED before 404 PLAYER_NOT_FOUND
        HttpResponse<String> rangeBeforeNotFound = sendJson("PUT",
                "/api/v1/auctions/" + auctionPublicId + "/players/999999", tokenA, "req-ord-range", """
                        {"firstName":"Ghost","role":"BATSMAN","basePrice":1000,"version":0}""");
        assertThat(rangeBeforeNotFound.statusCode()).isEqualTo(400);
        assertThat(rangeBeforeNotFound.body()).contains("\"errorCode\":\"VALIDATION_FAILED\"");

        // PlayerLots: putUp -> IN_BIDDING; edit/photo/delete refused with 409 PLAYER_IN_BIDDING
        PlayerLot lot = playerLots.putUp(internalAuctionId).orElseThrow();
        assertThat(playerCounts.hasPlayerInBidding(internalAuctionId)).isTrue();
        assertThatThrownBy(() -> playerLots.putUp(internalAuctionId))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo("LOT_ALREADY_OPEN");

        HttpResponse<String> editInBid = sendJson("PUT",
                "/api/v1/auctions/" + auctionPublicId + "/players/" + lot.id(), tokenA, "req-inbid-put", """
                        {"firstName":"X","role":"BATSMAN","version":0}""");
        assertThat(editInBid.statusCode()).isEqualTo(409);
        assertThat(editInBid.body()).contains("\"errorCode\":\"PLAYER_IN_BIDDING\"");

        HttpResponse<String> delInBid = sendJson("DELETE",
                "/api/v1/auctions/" + auctionPublicId + "/players/" + lot.id(), tokenA, "req-inbid-del", null);
        assertThat(delInBid.statusCode()).isEqualTo(409);
        assertThat(delInBid.body()).contains("\"errorCode\":\"PLAYER_IN_BIDDING\"");

        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2};
        HttpResponse<String> photoInBid = uploadPhoto(auctionPublicId, lot.id(), tokenA, "req-inbid-ph",
                "p.jpg", "image/jpeg", jpeg);
        assertThat(photoInBid.statusCode()).isEqualTo(409);
        assertThat(photoInBid.body()).contains("\"errorCode\":\"PLAYER_IN_BIDDING\"");

        // Record sale -> SOLD, then edit/delete -> 409 PLAYER_LOCKED (playerStatus=SOLD); soldTeamId filter works
        playerLots.recordSale(internalAuctionId, lot.id(), 55L, 10_000L, Instant.now());
        PlayerLot soldView = playerLots.findById(internalAuctionId, lot.id()).orElseThrow();
        assertThat(soldView.status()).isEqualTo(PlayerStatus.SOLD);
        assertThat(soldView.soldPrice()).isEqualTo(10_000L);
        assertThat(soldView.soldTeamId()).isEqualTo(55L);

        HttpResponse<String> editSold = sendJson("PUT",
                "/api/v1/auctions/" + auctionPublicId + "/players/" + lot.id(), tokenA, "req-sold-put", """
                        {"firstName":"X","role":"BATSMAN","version":0}""");
        assertThat(editSold.statusCode()).isEqualTo(409);
        assertThat(editSold.body())
                .contains("\"errorCode\":\"PLAYER_LOCKED\"")
                .contains("\"playerStatus\":\"SOLD\"");

        HttpResponse<String> soldList = sendJson("GET",
                "/api/v1/auctions/" + auctionPublicId + "/players?soldTeamId=55", null, "req-sold-filter", null);
        assertThat(soldList.statusCode()).isEqualTo(200);
        assertThat(soldList.body()).contains("\"id\":" + lot.id())
                .contains("\"soldPrice\":10000")
                .contains("\"soldTeamId\":55")
                .contains("\"soldAt\":");

        // Put up another and mark UNSOLD -> 409 PLAYER_LOCKED (playerStatus=UNSOLD)
        PlayerLot lot2 = playerLots.putUp(internalAuctionId).orElseThrow();
        playerLots.markUnsold(internalAuctionId, lot2.id());
        HttpResponse<String> delUnsold = sendJson("DELETE",
                "/api/v1/auctions/" + auctionPublicId + "/players/" + lot2.id(), tokenA, "req-unsold-del", null);
        assertThat(delUnsold.statusCode()).isEqualTo(409);
        assertThat(delUnsold.body())
                .contains("\"errorCode\":\"PLAYER_LOCKED\"")
                .contains("\"playerStatus\":\"UNSOLD\"");

        assertThat(playerLots.statusCounts(internalAuctionId))
                .isEqualTo(new PlayerStatusCounts(2, 0, 1, 1));
        assertThat(playerCounts.countAvailablePlayers(internalAuctionId)).isEqualTo(3);
        assertThat(List.of(p1, p2, p3, p4)).contains(lot.id(), lot2.id());

        // COMPLETED auction -> 409 AUCTION_LOCKED
        jdbc.sql("UPDATE auction_auction SET status = 'COMPLETED', completed_at = :now WHERE id = :id")
                .param("now", Timestamp.from(Instant.now())).param("id", internalAuctionId).update();
        HttpResponse<String> addCompleted = sendJson("POST",
                "/api/v1/auctions/" + auctionPublicId + "/players", tokenA, "req-comp-add", """
                        {"firstName":"Late","role":"BATSMAN"}""");
        assertThat(addCompleted.statusCode()).isEqualTo(409);
        assertThat(addCompleted.body()).contains("\"errorCode\":\"AUCTION_LOCKED\"");
    }

    private String createAuction(String token, String name, long minBid, long budget) throws Exception {
        HttpResponse<String> res = sendJson("POST", "/api/v1/auctions", token, "req-create-auction", """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": %d,
                  "minPlayersPerTeam": 11,
                  "maxPlayersPerTeam": 15,
                  "minBid": %d,
                  "bidIncrement": 500
                }
                """.formatted(name, Instant.now().plusSeconds(86_400), budget, minBid));
        assertThat(res.statusCode()).isEqualTo(201);
        Matcher m = STRING_ID.matcher(res.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private HttpResponse<String> uploadPhoto(String auctionId, long playerId, String token, String requestId,
                                             String filename, String contentType, byte[] bytes) throws Exception {
        String boundary = "----TestBoundary789";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpResponse<byte[]> raw = sendBytes("PUT",
                "/api/v1/auctions/" + auctionId + "/players/" + playerId + "/photo",
                token, requestId, out.toByteArray(), "multipart/form-data; boundary=" + boundary);
        return new StringResponseWrapper(raw);
    }

    private HttpResponse<String> sendJson(String method, String path, String token, String requestId, String json)
            throws Exception {
        byte[] body = json == null ? null : json.getBytes(StandardCharsets.UTF_8);
        String ct = json == null ? null : "application/json";
        return new StringResponseWrapper(sendBytes(method, path, token, requestId, body, ct));
    }

    private HttpResponse<byte[]> sendBytes(String method, String path, String token, String requestId,
                                           byte[] body) throws Exception {
        return sendBytes(method, path, token, requestId, body, null);
    }

    private HttpResponse<byte[]> sendBytes(String method, String path, String token, String requestId,
                                           byte[] body, String contentType) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (requestId != null) {
            builder.header("X-Request-Id", requestId);
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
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

    private static long extractNumericId(String json) {
        Matcher m = NUMERIC_ID.matcher(json);
        assertThat(m.find()).as("numeric id in %s", json).isTrue();
        return Long.parseLong(m.group(1));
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
}
