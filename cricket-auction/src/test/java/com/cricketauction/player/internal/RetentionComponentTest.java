package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.common.security.JwtProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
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
 * Developer component test for FEAT-027 (ADR-0027) on real PostgreSQL: the {@code maxRetainedPerTeam} setting,
 * retain / change / release with the price taken from and given back to the team purse, the limits, the edit
 * guards, start eligibility with retained players, and retained players in LIVE lots and results.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class RetentionComponentTest {

    private static final AtomicLong USER_SEQ = new AtomicLong(9_270_000L);
    private static final AtomicLong PHONE_SEQ = new AtomicLong(9827000001L);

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
    AuctionDirectory auctionDirectory;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void retentionIsOffUnlessTheAuctionSetsIt() throws Exception {
        String token = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String auction = createDraftAuction(token, "No Retain Cup", null);
        long auctionId = auctionDirectory.find(auction).id();
        List<Long> teams = insertTwoAcceptedTeams(auctionId);
        long player = createPlayer(token, auction, "Plain");

        HttpResponse<String> view = send("GET", "/api/v1/auctions/" + auction, token, null);
        assertThat(json(view).has("maxRetainedPerTeam")).isTrue();
        assertThat(json(view).get("maxRetainedPerTeam").isNull()).isTrue();

        HttpResponse<String> off = send("POST", retainedPath(auction, teams.get(0)), token,
                "{\"playerId\":" + player + ",\"price\":2000}");
        assertThat(off.statusCode()).as(off.body()).isEqualTo(409);
        assertThat(errorCode(off)).isEqualTo("RETENTION_NOT_ENABLED");
    }

    @Test
    void limitZeroMeansOffIsEchoedAsZeroAndCanBeTurnedOnAndOff() throws Exception {
        String token = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String auction = createDraftAuction(token, "Zero Cup", 0);
        long auctionId = auctionDirectory.find(auction).id();
        List<Long> teams = insertTwoAcceptedTeams(auctionId);
        long p1 = createPlayer(token, auction, "Z1");
        long p2 = createPlayer(token, auction, "Z2");
        String body = "{\"playerId\":%d,\"price\":2000}";

        assertThat(json(send("GET", "/api/v1/auctions/" + auction, token, null))
                .get("maxRetainedPerTeam").asInt()).isZero();
        HttpResponse<String> off = send("POST", retainedPath(auction, teams.get(0)), token, body.formatted(p1));
        assertThat(off.statusCode()).isEqualTo(409);
        assertThat(errorCode(off)).isEqualTo("RETENTION_NOT_ENABLED");

        long version = json(send("GET", "/api/v1/auctions/" + auction, token, null)).get("version").asLong();
        HttpResponse<String> on = send("PUT", "/api/v1/auctions/" + auction, token,
                auctionBody("Zero Cup", 15_000L, 1_000L, 3, version));
        assertThat(on.statusCode()).as(on.body()).isEqualTo(200);
        assertThat(send("POST", retainedPath(auction, teams.get(0)), token, body.formatted(p1)).statusCode())
                .isEqualTo(201);

        version = json(send("GET", "/api/v1/auctions/" + auction, token, null)).get("version").asLong();
        HttpResponse<String> refused = send("PUT", "/api/v1/auctions/" + auction, token,
                auctionBody("Zero Cup", 15_000L, 1_000L, 0, version));
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(errorCode(refused)).isEqualTo("VALIDATION_FAILED");
        assertThat(json(send("GET", "/api/v1/auctions/" + auction, token, null))
                .get("maxRetainedPerTeam").asInt()).isEqualTo(3);

        assertThat(send("DELETE", retainedPath(auction, teams.get(0)) + "/" + p1, token, null).statusCode())
                .isEqualTo(204);
        version = json(send("GET", "/api/v1/auctions/" + auction, token, null)).get("version").asLong();
        HttpResponse<String> zeroed = send("PUT", "/api/v1/auctions/" + auction, token,
                auctionBody("Zero Cup", 15_000L, 1_000L, 0, version));
        assertThat(zeroed.statusCode()).as(zeroed.body()).isEqualTo(200);
        assertThat(json(zeroed).get("maxRetainedPerTeam").asInt()).isZero();
        assertThat(errorCode(send("POST", retainedPath(auction, teams.get(0)), token, body.formatted(p2))))
                .isEqualTo("RETENTION_NOT_ENABLED");
    }

    @Test
    void retainChangeReleaseMoveMoneyThroughThePurseAndAreGuarded() throws Exception {
        String token = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String otherToken = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String auction = createDraftAuction(token, "Retain Cup", 2);
        long auctionId = auctionDirectory.find(auction).id();
        List<Long> teams = insertTwoAcceptedTeams(auctionId);
        long teamA = teams.get(0);
        long teamB = teams.get(1);
        List<Long> players = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            players.add(createPlayer(token, auction, "P" + i));
        }
        long p1 = players.get(0);
        long p2 = players.get(1);
        long p3 = players.get(2);
        long p4 = players.get(3);

        // Ownership and validation
        HttpResponse<String> notOwner = send("POST", retainedPath(auction, teamA), otherToken,
                "{\"playerId\":" + p1 + ",\"price\":2000}");
        assertThat(notOwner.statusCode()).isEqualTo(403);
        assertThat(errorCode(notOwner)).isEqualTo("NOT_AUCTION_OWNER");
        for (String body : List.of(
                "{\"playerId\":" + p1 + ",\"price\":1500}",        // not round
                "{\"playerId\":" + p1 + ",\"price\":\"2000\"}",    // string
                "{\"playerId\":" + p1 + ",\"price\":500}",         // below minBid 1000
                "{\"playerId\":" + p1 + ",\"price\":2000,\"captaincy\":\"BOSS\"}")) { // invalid captaincy
            HttpResponse<String> bad = send("POST", retainedPath(auction, teamA), token, body);
            assertThat(bad.statusCode()).as(body + " -> " + bad.body()).isEqualTo(400);
            assertThat(errorCode(bad)).isEqualTo("VALIDATION_FAILED");
        }
        HttpResponse<String> unknownTeam = send("POST", retainedPath(auction, 99_999_999L), token,
                "{\"playerId\":" + p1 + ",\"price\":2000}");
        assertThat(unknownTeam.statusCode()).isEqualTo(404);
        assertThat(errorCode(unknownTeam)).isEqualTo("TEAM_NOT_FOUND");
        HttpResponse<String> unknownPlayer = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":99999999,\"price\":2000}");
        assertThat(unknownPlayer.statusCode()).isEqualTo(404);
        assertThat(errorCode(unknownPlayer)).isEqualTo("PLAYER_NOT_FOUND");

        // Retain: player SOLD + retained, price taken from the purse
        HttpResponse<String> retained = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p1 + ",\"price\":2000}");
        assertThat(retained.statusCode()).as(retained.body()).isEqualTo(201);
        assertThat(retained.headers().firstValue("Location")).hasValueSatisfying(
                l -> assertThat(l).endsWith("/players/" + p1));
        JsonNode retainedJson = json(retained);
        assertThat(retainedJson.get("status").asString()).isEqualTo("SOLD");
        assertThat(retainedJson.get("retained").asBoolean()).isTrue();
        assertThat(retainedJson.get("captaincy").asString()).as("FEAT-036 plain retained").isEqualTo("RETAINED");
        assertThat(retainedJson.get("soldPrice").asLong()).isEqualTo(2_000L);
        assertThat(retainedJson.get("soldTeamId").asLong()).isEqualTo(teamA);
        assertThat(purse(teamA)).containsEntry("spent", 2_000L).containsEntry("squadSize", 1L);

        HttpResponse<String> again = send("POST", retainedPath(auction, teamB), token,
                "{\"playerId\":" + p1 + ",\"price\":2000}");
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(errorCode(again)).isEqualTo("PLAYER_NOT_AVAILABLE");

        assertThat(send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":\"" + p2 + "\",\"price\":3000}").statusCode()).isEqualTo(201);
        HttpResponse<String> limit = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p3 + ",\"price\":1000}");
        assertThat(limit.statusCode()).isEqualTo(409);
        assertThat(errorCode(limit)).isEqualTo("RETENTION_LIMIT_REACHED");
        assertThat(json(limit).get("maxRetainedPerTeam").asInt()).isEqualTo(2);

        // Purse: over budget, and leaving too little for the minimum squad; nothing is written
        HttpResponse<String> overBudget = send("POST", retainedPath(auction, teamB), token,
                "{\"playerId\":" + p3 + ",\"price\":20000}");
        assertThat(overBudget.statusCode()).isEqualTo(409);
        assertThat(errorCode(overBudget)).isEqualTo("PURSE_CHECK_FAILED");
        assertThat(purse(teamB)).containsEntry("spent", 0L).containsEntry("squadSize", 0L);
        assertThat(send("POST", retainedPath(auction, teamB), token,
                "{\"playerId\":" + p3 + ",\"price\":10000}").statusCode()).isEqualTo(201);
        // 5,000 more leaves 0 for the one player team B still needs at min bid 1,000 (BR-4)
        HttpResponse<String> squadShort = send("POST", retainedPath(auction, teamB), token,
                "{\"playerId\":" + p4 + ",\"price\":5000}");
        assertThat(squadShort.statusCode()).isEqualTo(409);
        assertThat(errorCode(squadShort)).isEqualTo("PURSE_CHECK_FAILED");
        assertThat(purse(teamB)).containsEntry("spent", 10_000L).containsEntry("squadSize", 1L);
        assertThat(playerStatus(p4)).isEqualTo("AVAILABLE");

        // Change: old price given back, new price taken
        HttpResponse<String> changed = send("PUT", retainedPath(auction, teamA) + "/" + p2, token,
                "{\"price\":5000}");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(json(changed).get("soldPrice").asLong()).isEqualTo(5_000L);
        assertThat(purse(teamA)).containsEntry("spent", 7_000L).containsEntry("squadSize", 2L);
        HttpResponse<String> wrongTeam = send("PUT", retainedPath(auction, teamB) + "/" + p2, token,
                "{\"price\":5000}");
        assertThat(wrongTeam.statusCode()).isEqualTo(404);
        assertThat(errorCode(wrongTeam)).isEqualTo("PLAYER_NOT_FOUND");

        // Guards (BR-9): team with retained players, retained player delete, auction edits below what is retained
        HttpResponse<String> teamDelete = send("DELETE", "/api/v1/auctions/" + auction + "/teams/" + teamA,
                token, null);
        assertThat(teamDelete.statusCode()).isEqualTo(409);
        assertThat(errorCode(teamDelete)).isEqualTo("TEAM_HAS_RETAINED_PLAYERS");
        HttpResponse<String> playerDelete = send("DELETE", "/api/v1/auctions/" + auction + "/players/" + p1,
                token, null);
        assertThat(playerDelete.statusCode()).isEqualTo(409);
        assertThat(errorCode(playerDelete)).isEqualTo("PLAYER_RETAINED");

        long version = json(send("GET", "/api/v1/auctions/" + auction, token, null)).get("version").asLong();
        // budget 6,000 (min bid 100 keeps the 7% rule) is below team A's 7,000 spent; limit 1 is below its 2 retained
        HttpResponse<String> shrink = send("PUT", "/api/v1/auctions/" + auction, token,
                auctionBody("Retain Cup", 6_000L, 100L, 1, version));
        assertThat(shrink.statusCode()).as(shrink.body()).isEqualTo(409);
        assertThat(errorCode(shrink)).isEqualTo("VALIDATION_FAILED");
        assertThat(shrink.body()).contains("budgetPerTeam").contains("maxRetainedPerTeam");
        HttpResponse<String> retentionOff = send("PUT", "/api/v1/auctions/" + auction, token,
                auctionBody("Retain Cup", 15_000L, 1_000L, null, version));
        assertThat(retentionOff.statusCode()).isEqualTo(409);
        assertThat(errorCode(retentionOff)).isEqualTo("VALIDATION_FAILED");

        // Release: purse refunded and player back in the pool
        assertThat(send("DELETE", retainedPath(auction, teamA) + "/" + p1, token, null).statusCode())
                .isEqualTo(204);
        assertThat(purse(teamA)).containsEntry("spent", 5_000L).containsEntry("squadSize", 1L);
        assertThat(playerStatus(p1)).isEqualTo("AVAILABLE");
        assertThat(send("DELETE", retainedPath(auction, teamA) + "/" + p1, token, null).statusCode())
                .isEqualTo(404);

        // Database rules hold even without the service
        assertThat(rejectedByDatabase(() -> jdbc.sql("UPDATE player_player SET retained = true WHERE id = :id")
                .param("id", p1).update())).isTrue();
        assertThat(rejectedByDatabase(() -> jdbc.sql("UPDATE auction_auction SET max_retained_per_team = 5 "
                + "WHERE id = :id").param("id", auctionId).update())).isTrue();

        // Start: R = (T − 1) × M + m − r = 1 × 4 + 3 − 2 = 5; 7 players are not SOLD
        JsonNode readiness = json(send("GET", "/api/v1/auctions/" + auction, token, null)).get("startReadiness");
        assertThat(readiness.get("minPlayersToStart").asInt()).isEqualTo(5);
        assertThat(readiness.get("players").asInt()).isEqualTo(7);
        assertThat(readiness.get("eligible").asBoolean()).isTrue();
        HttpResponse<String> started = send("POST", "/api/v1/auctions/" + auction + "/start", token, null);
        assertThat(started.statusCode()).as(started.body()).isEqualTo(200);

        HttpResponse<String> lateRetain = send("POST", retainedPath(auction, teamB), token,
                "{\"playerId\":" + p4 + ",\"price\":2000}");
        assertThat(lateRetain.statusCode()).isEqualTo(409);
        assertThat(errorCode(lateRetain)).isEqualTo("AUCTION_LOCKED");
        HttpResponse<String> lateRelease = send("DELETE", retainedPath(auction, teamA) + "/" + p2, token, null);
        assertThat(lateRelease.statusCode()).isEqualTo(409);
        assertThat(errorCode(lateRelease)).isEqualTo("AUCTION_LOCKED");

        HttpResponse<String> teamsView = send("GET", "/api/v1/auctions/" + auction + "/teams", token, null);
        JsonNode teamAJson = null;
        for (JsonNode team : json(teamsView)) {
            if (team.get("id").asLong() == teamA) {
                teamAJson = team;
            }
        }
        assertThat(teamAJson).isNotNull();
        assertThat(teamAJson.get("purse").get("spent").asLong()).isEqualTo(5_000L);
        assertThat(teamAJson.get("purse").get("squadSize").asInt()).isEqualTo(1);

        // LIVE lots never pick the retained player
        for (int i = 0; i < 6; i++) { // one player stays AVAILABLE so the pool never runs dry
            HttpResponse<String> putUp = send("POST", "/api/v1/auctions/" + auction + "/lots", token, null);
            assertThat(putUp.statusCode()).as(putUp.body()).isEqualTo(201);
            JsonNode lot = json(putUp).get("lot");
            assertThat(lot.get("player").get("id").asLong()).isNotIn(p2, p3);
            HttpResponse<String> unsold = send("POST", "/api/v1/auctions/" + auction + "/lots/current/unsold",
                    token, "{\"lotId\":\"" + lot.get("lotId").asString() + "\",\"version\":0}");
            assertThat(unsold.statusCode()).as(unsold.body()).isEqualTo(200);
        }

        // Results and card show the retained player; MVP leaves it out
        assertThat(send("POST", "/api/v1/auctions/" + auction + "/complete", token, null).statusCode())
                .isEqualTo(200);
        JsonNode results = json(send("GET", "/api/v1/auctions/" + auction + "/results/players?size=50", token, null));
        JsonNode p2Result = null;
        for (JsonNode item : results.get("items")) {
            if (item.get("playerId").asLong() == p2) {
                p2Result = item;
            } else if (item.get("playerId").asLong() == p3) {
                assertThat(item.get("retained").asBoolean()).isTrue();
            } else {
                assertThat(item.has("retained")).as("retained is shown only on retained players").isFalse();
            }
        }
        assertThat(p2Result).isNotNull();
        assertThat(p2Result.get("result").asString()).isEqualTo("SOLD");
        assertThat(p2Result.get("retained").asBoolean()).isTrue();
        assertThat(p2Result.get("soldPrice").asLong()).isEqualTo(5_000L);
        assertThat(p2Result.get("captaincy").asString()).isEqualTo("RETAINED");

        JsonNode mvp = json(send("GET", "/api/v1/auctions/" + auction + "/results/mvp?size=50", token, null));
        for (JsonNode item : mvp.get("items")) {
            assertThat(item.get("playerId").asLong()).isNotIn(p2, p3);
        }

        HttpResponse<String> card = send("GET", "/api/v1/auctions/" + auction + "/results/players/" + p2, null, null);
        assertThat(card.statusCode()).as(card.body()).isEqualTo(200);
        assertThat(json(card).get("retained").asBoolean()).isTrue();
        assertThat(json(card).get("captaincy").asString()).isEqualTo("RETAINED");
        assertThat(json(card).get("bidCount").asInt()).isZero();
        assertThat(json(card).get("soldPrice").asLong()).isEqualTo(5_000L);
    }

    @Test
    void captainAndViceCaptainAreOnePerTeamAndClearedOnRelease() throws Exception {
        String token = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String auction = createDraftAuction(token, "Captain Cup", 3);
        long auctionId = auctionDirectory.find(auction).id();
        List<Long> teams = insertTwoAcceptedTeams(auctionId);
        long teamA = teams.get(0);
        long teamB = teams.get(1);
        long p1 = createPlayer(token, auction, "C1");
        long p2 = createPlayer(token, auction, "C2");
        long p3 = createPlayer(token, auction, "C3");
        long p4 = createPlayer(token, auction, "C4");

        // AC-1: retain as captain
        HttpResponse<String> captain = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p1 + ",\"price\":2000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(captain.statusCode()).as(captain.body()).isEqualTo(201);
        assertThat(json(captain).get("captaincy").asString()).isEqualTo("CAPTAIN");

        // AC-2: a second captain is refused on retain and on change; a vice-captain is still free
        HttpResponse<String> taken = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p2 + ",\"price\":2000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(taken.statusCode()).isEqualTo(409);
        assertThat(errorCode(taken)).isEqualTo("CAPTAINCY_TAKEN");
        assertThat(playerStatus(p2)).isEqualTo("AVAILABLE");
        assertThat(purse(teamA)).containsEntry("spent", 2_000L).containsEntry("squadSize", 1L);
        HttpResponse<String> vice = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p2 + ",\"price\":2000,\"captaincy\":\"VICE_CAPTAIN\"}");
        assertThat(vice.statusCode()).as(vice.body()).isEqualTo(201);
        assertThat(json(vice).get("captaincy").asString()).isEqualTo("VICE_CAPTAIN");
        assertThat(send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p3 + ",\"price\":2000}").statusCode()).isEqualTo(201);
        HttpResponse<String> changeTaken = send("PUT", retainedPath(auction, teamA) + "/" + p3, token,
                "{\"price\":2000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(changeTaken.statusCode()).isEqualTo(409);
        assertThat(errorCode(changeTaken)).isEqualTo("CAPTAINCY_TAKEN");
        // A player cannot hold both; moving to the other role is refused while it is taken
        HttpResponse<String> swap = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":2000,\"captaincy\":\"VICE_CAPTAIN\"}");
        assertThat(swap.statusCode()).isEqualTo(409);
        assertThat(errorCode(swap)).isEqualTo("CAPTAINCY_TAKEN");

        // Another team has its own captain
        HttpResponse<String> otherTeam = send("POST", retainedPath(auction, teamB), token,
                "{\"playerId\":" + p4 + ",\"price\":2000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(otherTeam.statusCode()).as(otherTeam.body()).isEqualTo(201);

        // Same role again on the holder is fine; invalid value is 400
        HttpResponse<String> same = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":3000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(same.statusCode()).as(same.body()).isEqualTo(200);
        assertThat(json(same).get("captaincy").asString()).isEqualTo("CAPTAIN");
        HttpResponse<String> bad = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":3000,\"captaincy\":\"BOSS\"}");
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(errorCode(bad)).isEqualTo("VALIDATION_FAILED");

        // Q44: a missing captaincy key keeps the badge; only an explicit null clears it
        HttpResponse<String> priceOnly = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":4000}");
        assertThat(priceOnly.statusCode()).as(priceOnly.body()).isEqualTo(200);
        assertThat(json(priceOnly).get("captaincy").asString()).isEqualTo("CAPTAIN");
        assertThat(captaincyOf(p1)).isEqualTo("CAPTAIN");
        assertThat(send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":3000}").statusCode()).isEqualTo(200);

        // AC-3: clear the captain, then another player can take it
        HttpResponse<String> cleared = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":3000,\"captaincy\":null}");
        assertThat(cleared.statusCode()).as(cleared.body()).isEqualTo(200);
        assertThat(json(cleared).get("captaincy").asString()).isEqualTo("RETAINED");
        assertThat(captaincyOf(p1)).as("RETAINED is never stored").isNull();
        HttpResponse<String> moved = send("PUT", retainedPath(auction, teamA) + "/" + p3, token,
                "{\"price\":2000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        assertThat(json(moved).get("captaincy").asString()).isEqualTo("CAPTAIN");

        // AC-4: releasing the vice-captain frees the role
        assertThat(send("DELETE", retainedPath(auction, teamA) + "/" + p2, token, null).statusCode())
                .isEqualTo(204);
        assertThat(captaincyOf(p2)).isNull();
        HttpResponse<String> viceAgain = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                "{\"price\":3000,\"captaincy\":\"VICE_CAPTAIN\"}");
        assertThat(viceAgain.statusCode()).as(viceAgain.body()).isEqualTo(200);
        assertThat(captaincyOf(p1)).isEqualTo("VICE_CAPTAIN");
    }

    @Test
    void retainedTagIsShownAndSendableButNeverStored() throws Exception {
        String token = token(USER_SEQ.getAndIncrement(), "AUCTIONEER");
        String auction = createDraftAuction(token, "Tag Cup", 3);
        long auctionId = auctionDirectory.find(auction).id();
        long teamA = insertTwoAcceptedTeams(auctionId).get(0);
        long p1 = createPlayer(token, auction, "T1");
        long p2 = createPlayer(token, auction, "T2");
        long p3 = createPlayer(token, auction, "T3");
        long p4 = createPlayer(token, auction, "T4");

        // AC-12: RETAINED in the retain body is accepted, takes no slot, and is shown
        HttpResponse<String> plain = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p1 + ",\"price\":2000,\"captaincy\":\"RETAINED\"}");
        assertThat(plain.statusCode()).as(plain.body()).isEqualTo(201);
        assertThat(json(plain).get("captaincy").asString()).isEqualTo("RETAINED");
        assertThat(captaincyOf(p1)).isNull();
        assertThat(send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p2 + ",\"price\":2000,\"captaincy\":\"CAPTAIN\"}").statusCode()).isEqualTo(201);

        // AC-2: detail read; AC-7: a player that is not retained has null
        JsonNode detail = json(send("GET", "/api/v1/auctions/" + auction + "/players/" + p1, token, null));
        assertThat(detail.get("retained").asBoolean()).isTrue();
        assertThat(detail.get("captaincy").asString()).isEqualTo("RETAINED");
        JsonNode available = json(send("GET", "/api/v1/auctions/" + auction + "/players/" + p3, token, null));
        assertThat(available.get("retained").asBoolean()).isFalse();
        assertThat(available.get("captaincy").isNull()).isTrue();

        // AC-13: the captain changed to RETAINED frees the slot; other spellings are 400
        HttpResponse<String> demote = send("PUT", retainedPath(auction, teamA) + "/" + p2, token,
                "{\"price\":2000,\"captaincy\":\"RETAINED\"}");
        assertThat(demote.statusCode()).as(demote.body()).isEqualTo(200);
        assertThat(json(demote).get("captaincy").asString()).isEqualTo("RETAINED");
        assertThat(captaincyOf(p2)).isNull();
        HttpResponse<String> newCaptain = send("POST", retainedPath(auction, teamA), token,
                "{\"playerId\":" + p4 + ",\"price\":2000,\"captaincy\":\"CAPTAIN\"}");
        assertThat(newCaptain.statusCode()).as(newCaptain.body()).isEqualTo(201);
        for (String bad : List.of("\"retained\"", "\"captain\"", "\"\"")) {
            HttpResponse<String> rejected = send("PUT", retainedPath(auction, teamA) + "/" + p1, token,
                    "{\"price\":2000,\"captaincy\":" + bad + "}");
            assertThat(rejected.statusCode()).as(bad).isEqualTo(400);
            assertThat(errorCode(rejected)).isEqualTo("VALIDATION_FAILED");
        }

        // AC-6: release goes back to null
        assertThat(send("DELETE", retainedPath(auction, teamA) + "/" + p1, token, null).statusCode()).isEqualTo(204);
        JsonNode released = json(send("GET", "/api/v1/auctions/" + auction + "/players/" + p1, token, null));
        assertThat(released.get("retained").asBoolean()).isFalse();
        assertThat(released.get("captaincy").isNull()).isTrue();
    }

    private String captaincyOf(long playerId) {
        return jdbc.sql("SELECT captaincy FROM player_player WHERE id = :id")
                .param("id", playerId).query(String.class).optional().orElse(null);
    }

    private boolean rejectedByDatabase(Runnable statement) {
        try {
            statement.run();
            return false;
        } catch (DataIntegrityViolationException e) {
            return true;
        }
    }

    private Map<String, Object> purse(long teamId) {
        return jdbc.sql("SELECT spent, squad_size FROM team_team WHERE id = :id")
                .param("id", teamId)
                .query((rs, n) -> Map.<String, Object>of("spent", rs.getLong("spent"),
                        "squadSize", (long) rs.getInt("squad_size")))
                .single();
    }

    private String playerStatus(long playerId) {
        return jdbc.sql("SELECT status FROM player_player WHERE id = :id")
                .param("id", playerId).query(String.class).single();
    }

    private static String retainedPath(String auctionId, long teamId) {
        return "/api/v1/auctions/" + auctionId + "/teams/" + teamId + "/retained";
    }

    private String errorCode(HttpResponse<String> response) {
        return json(response).get("errorCode").asString();
    }

    private JsonNode json(HttpResponse<String> response) {
        return jsonMapper.readTree(response.body());
    }

    private static String auctionBody(String name, long budget, long minBid, Integer maxRetained, Long version) {
        String retainedField = maxRetained == null ? "" : ",\"maxRetainedPerTeam\":" + maxRetained;
        String versionField = version == null ? "" : ",\"version\":" + version;
        return """
                {
                  "name": "%s",
                  "scheduledStartAt": "%s",
                  "budgetPerTeam": %d,
                  "minPlayersPerTeam": 3,
                  "maxPlayersPerTeam": 4,
                  "minBid": %d,
                  "bidIncrement": 500%s%s
                }
                """.formatted(name, Instant.now().plusSeconds(3_600), budget, minBid, retainedField, versionField);
    }

    private String createDraftAuction(String token, String name, Integer maxRetained) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions", token,
                auctionBody(name, 15_000L, 1_000L, maxRetained, null));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        JsonNode body = json(res);
        if (maxRetained != null) {
            assertThat(body.get("maxRetainedPerTeam").asInt()).isEqualTo(maxRetained);
        }
        return body.get("id").asString();
    }

    private long createPlayer(String token, String auctionId, String firstName) throws Exception {
        HttpResponse<String> res = send("POST", "/api/v1/auctions/" + auctionId + "/players", token,
                "{\"firstName\":\"" + firstName + "\",\"role\":\"BATSMAN\"}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
        return json(res).get("id").asLong();
    }

    private List<Long> insertTwoAcceptedTeams(long auctionId) {
        Timestamp now = Timestamp.from(Instant.now());
        List<Long> ids = new ArrayList<>();
        for (String teamName : List.of("Team Alpha", "Team Beta")) {
            long owner = registeredUser();
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.sql("INSERT INTO team_team(auction_id, name, owner_user_id, owner_status, created_at, updated_at) "
                            + "VALUES (:a, :name, :owner, 'ACCEPTED', :now, :now)")
                    .param("a", auctionId).param("name", teamName).param("owner", owner).param("now", now)
                    .update(keys, "id");
            ids.add(keys.getKeyAs(Long.class));
        }
        return ids;
    }

    private long registeredUser() {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "VALUES (:phone, 'Owner', 'User', :now, :now)")
                .param("phone", "+91" + PHONE_SEQ.getAndIncrement())
                .param("now", Timestamp.from(Instant.now()))
                .update(keys, "id");
        return keys.getKeyAs(Long.class);
    }

    private HttpResponse<String> send(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", "req-feat027-" + method.toLowerCase());
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String token(long userId, String role) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("roles", List.of(role))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
