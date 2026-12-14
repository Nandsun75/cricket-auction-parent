package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.TeamTestHelper.teamPath;
import static io.restassured.RestAssured.given;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers for FEAT-017 (team owner invitations, owner's auctions, start readiness and action items).
 * Owned by the functional-tester agent; never imports application classes.
 */
final class OwnerInvitationTestHelper {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private OwnerInvitationTestHelper() {}

    // ---------------------------------------------------------------- accept / reject

    static String acceptPath(String auctionId, Object teamId) {
        return teamPath(auctionId, teamId) + "/accept";
    }

    static String rejectPath(String auctionId, Object teamId) {
        return teamPath(auctionId, teamId) + "/reject";
    }

    static Response accept(String token, String auctionId, Object teamId) {
        return authed(token).post(acceptPath(auctionId, teamId));
    }

    static Response reject(String token, String auctionId, Object teamId) {
        return authed(token).post(rejectPath(auctionId, teamId));
    }

    /** {@code null} token sends no Authorization header. */
    static RequestSpecification authed(String token) {
        return token == null ? given() : given().auth().oauth2(token);
    }

    // ---------------------------------------------------------------- auctions

    /** A DRAFT auction of {@code auctioneer} with the given m / M, starting in {@code daysAhead} days. */
    static String createAuction(TestUser auctioneer, int minPlayersPerTeam, int maxPlayersPerTeam, long daysAhead) {
        return createAuctionId(auctioneer.accessToken(), auctionBody(minPlayersPerTeam, maxPlayersPerTeam, daysAhead));
    }

    static String createAuction(TestUser auctioneer, int minPlayersPerTeam, int maxPlayersPerTeam) {
        return createAuction(auctioneer, minPlayersPerTeam, maxPlayersPerTeam, 1);
    }

    static Map<String, Object> auctionBody(int minPlayersPerTeam, int maxPlayersPerTeam, long daysAhead) {
        Instant start = futureInstant(daysAhead, ChronoUnit.DAYS);
        Map<String, Object> body = validCreateBody("Owners Cup " + letters(6), start);
        body.put("minPlayersPerTeam", minPlayersPerTeam);
        body.put("maxPlayersPerTeam", maxPlayersPerTeam);
        return body;
    }

    /** Adds {@code count} players (no phone, no base price) to the auction, expecting 201 each. */
    static void addPlayers(String token, String auctionId, int count) {
        for (int i = 0; i < count; i++) {
            postPlayer(token, auctionId, minimalPlayerBody("Player" + letters(5), "BATSMAN"))
                    .then()
                    .statusCode(201);
        }
    }

    static Response list(String token, Map<String, ?> query) {
        RequestSpecification spec = authed(token);
        query.forEach(spec::queryParam);
        return spec.get(AUCTIONS);
    }

    static Response list(String token) {
        return list(token, Map.of());
    }

    static Response get(String token, String auctionId) {
        return authed(token).get(AUCTIONS + "/" + auctionId);
    }

    /** The list item with the given auction id, or {@code null}. */
    static Map<String, Object> findItem(Response list, String auctionId) {
        List<Map<String, Object>> items = list.path("items");
        return items.stream().filter(m -> auctionId.equals(m.get("id"))).findFirst().orElse(null);
    }

    static List<String> itemIds(Response list) {
        List<String> ids = list.path("items[*].id");
        return ids == null ? List.of() : new ArrayList<>(ids);
    }

    static Map<String, Object> body(Response response) {
        return response.path("$");
    }

    // ---------------------------------------------------------------- expected values

    static Map<String, Object> readiness(
            int teams, int players, int minPlayersToStart, int accepted, int pending, int rejected, boolean eligible) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("teams", teams);
        m.put("players", players);
        m.put("minPlayersToStart", minPlayersToStart);
        m.put("ownersAccepted", accepted);
        m.put("ownersPending", pending);
        m.put("ownersRejected", rejected);
        m.put("eligible", eligible);
        return m;
    }

    static Map<String, Object> actionItem(String code, int count, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("count", count);
        m.put("message", message);
        return m;
    }

    static Map<String, Object> myTeam(long id, String name, String ownerStatus) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", (int) id);
        m.put("name", name);
        m.put("ownerStatus", ownerStatus);
        return m;
    }

    // ---------------------------------------------------------------- misc

    static String letters(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append((char) ('a' + RANDOM.nextInt(26)));
        }
        return sb.toString();
    }

    /** A random 12-character id that no auction has (FEAT-002 public id shape). */
    static String unknownAuctionId() {
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            sb.append(ALNUM.charAt(RANDOM.nextInt(ALNUM.length())));
        }
        return sb.toString();
    }

    static long version(Response team) {
        return ((Number) team.path("version")).longValue();
    }
}
