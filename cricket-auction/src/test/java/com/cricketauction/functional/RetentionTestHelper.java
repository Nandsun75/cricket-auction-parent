package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers for FEAT-027 (retained players: auction setting, retain, change and release). Owned by the
 * functional-tester agent; never imports application classes.
 */
final class RetentionTestHelper {

    /**
     * Status the story's error list gives for {@code VALIDATION_FAILED} (422). Earlier stories and ADR-0021 answer 400;
     * if the BA settles on 400 for this story, change only this constant.
     */
    static final int VALIDATION_STATUS = 422;

    private static final String[] ROLES = {"BATSMAN", "BOWLER", "ALL_ROUNDER", "WICKET_KEEPER"};

    private RetentionTestHelper() {}

    // ---------------------------------------------------------------- paths and calls

    static String retainedPath(String auctionId, Object teamId) {
        return AUCTIONS + "/" + auctionId + "/teams/" + teamId + "/retained";
    }

    static String retainedPlayerPath(String auctionId, Object teamId, Object playerId) {
        return retainedPath(auctionId, teamId) + "/" + playerId;
    }

    static Map<String, Object> retainBody(Object playerId, Object price) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playerId", playerId);
        body.put("price", price);
        body.put("captaincy", null);
        return body;
    }

    static Map<String, Object> priceBody(Object price) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("price", price);
        body.put("captaincy", null);
        return body;
    }

    /** POST …/teams/{teamId}/retained with any body; {@code null} token sends no Authorization header. */
    static Response retainRaw(String token, String auctionId, Object teamId, Object body) {
        return authed(token).contentType(ContentType.JSON).body(body).post(retainedPath(auctionId, teamId));
    }

    /** Retains with the contract's body shape: playerId as a string, the price and captaincy null. */
    static Response retain(String token, String auctionId, Object teamId, long playerId, long price) {
        return retainRaw(token, auctionId, teamId, retainBody(String.valueOf(playerId), price));
    }

    static Response changePrice(String token, String auctionId, Object teamId, Object playerId, Object price) {
        return authed(token)
                .contentType(ContentType.JSON)
                .body(priceBody(price))
                .put(retainedPlayerPath(auctionId, teamId, playerId));
    }

    static Response release(String token, String auctionId, Object teamId, Object playerId) {
        return authed(token).delete(retainedPlayerPath(auctionId, teamId, playerId));
    }

    // ---------------------------------------------------------------- fixtures

    /** A DRAFT auction (no base prices on players), its teams and players, plus the body it was created with. */
    record Fixture(
            TestUser a, String auctionId, Map<String, Object> body, List<TestUser> owners, List<Long> teams,
            List<Long> players) {

        String token() {
            return a.accessToken();
        }

        String id() {
            return auctionId;
        }

        long team(int i) {
            return teams.get(i);
        }

        long player(int i) {
            return players.get(i);
        }

        TestUser owner(int i) {
            return owners.get(i);
        }
    }

    static Map<String, Object> retentionAuctionBody(
            long budget, long minBid, int minPlayers, int maxPlayers, Integer maxRetained) {
        Map<String, Object> body = validCreateBody("Retention Cup " + letters(6), futureInstant(1, ChronoUnit.DAYS));
        body.put("budgetPerTeam", budget);
        body.put("minBid", minBid);
        body.put("bidIncrement", minBid);
        body.put("minPlayersPerTeam", minPlayers);
        body.put("maxPlayersPerTeam", maxPlayers);
        if (maxRetained != null) {
            body.put("maxRetainedPerTeam", maxRetained);
        }
        return body;
    }

    /**
     * A DRAFT auction of a fresh auctioneer with {@code teamCount} teams (owners accept when {@code acceptOwners}) and
     * {@code playerCount} players without a base price.
     */
    static Fixture fixture(
            long budget,
            long minBid,
            int minPlayers,
            int maxPlayers,
            Integer maxRetained,
            int teamCount,
            int playerCount,
            boolean acceptOwners) {
        TestUser a = freshAuctioneer();
        Map<String, Object> body = retentionAuctionBody(budget, minBid, minPlayers, maxPlayers, maxRetained);
        String auctionId = createAuctionId(a.accessToken(), body);
        List<TestUser> owners = new ArrayList<>();
        List<Long> teams = new ArrayList<>();
        for (int i = 0; i < teamCount; i++) {
            TestUser owner = freshOwner();
            long teamId = createTeamId(a.accessToken(), auctionId, "Team " + (i + 1) + " " + letters(6), owner.phone());
            if (acceptOwners) {
                accept(owner.accessToken(), auctionId, teamId).then().statusCode(200);
            }
            owners.add(owner);
            teams.add(teamId);
        }
        List<Long> players = new ArrayList<>();
        for (int i = 0; i < playerCount; i++) {
            players.add(createPlayerId(
                    a.accessToken(),
                    auctionId,
                    validPlayerWithoutPhone("Player" + (i + 1) + letters(3), "Last" + (i + 1), ROLES[i % 4], null)));
        }
        return new Fixture(a, auctionId, body, owners, teams, players);
    }

    /** The common fixture: budget 100,000, minBid 1,000, the given min/max, limit and sizes. */
    static Fixture fixture(int minPlayers, int maxPlayers, Integer maxRetained, int teamCount, int playerCount) {
        return fixture(100_000L, 1_000L, minPlayers, maxPlayers, maxRetained, teamCount, playerCount, false);
    }

    /** PUT /auctions/{id} with the creation body, the overrides and the current version. */
    static Response editAuction(Fixture f, Map<String, Object> overrides) {
        Map<String, Object> body = new LinkedHashMap<>(f.body());
        body.putAll(overrides);
        return putAuction(f.token(), f.id(), editBody(body, auctionVersion(f.id())));
    }

    static Response setMaxRetained(Fixture f, Integer value) {
        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("maxRetainedPerTeam", value);
        return editAuction(f, overrides);
    }

    // ---------------------------------------------------------------- assertions

    /** Asserts a 201/200 retain or change response: the player, SOLD to the team at the price, retained. */
    static Map<String, Object> assertRetainedPlayer(Response response, int status, long playerId, long teamId, long price) {
        assertThat(response.statusCode()).as("status of %s", response.asString()).isEqualTo(status);
        Map<String, Object> player = response.path("$");
        assertRetainedPlayer(player, playerId, teamId, price);
        return player;
    }

    static void assertRetainedPlayer(Map<String, Object> player, long playerId, long teamId, long price) {
        assertThat(((Number) player.get("id")).longValue()).isEqualTo(playerId);
        assertThat(player.get("status")).isEqualTo("SOLD");
        assertThat(player.get("retained")).isEqualTo(true);
        assertThat(((Number) player.get("soldTeamId")).longValue()).isEqualTo(teamId);
        assertThat(((Number) player.get("soldPrice")).longValue()).isEqualTo(price);
        assertThat(player.get("captaincy")).isNull();
    }

    static void assertValidationFailed(Response response) {
        assertProblem(response, VALIDATION_STATUS, "VALIDATION_FAILED");
    }

    /** GET of one player as the auctioneer, expecting 200. */
    static Map<String, Object> player(Fixture f, long playerId) {
        return PlayerTestHelper.getPlayer(f.token(), f.id(), playerId).then().statusCode(200).extract().path("$");
    }

    static void assertAvailableNotRetained(Fixture f, long playerId) {
        Map<String, Object> p = player(f, playerId);
        assertThat(p.get("status")).isEqualTo("AVAILABLE");
        assertThat(p.get("retained")).isEqualTo(false);
        assertThat(p).doesNotContainKeys("soldPrice", "soldTeamId");
    }

    /** The team's purse, read through the team read (shown from LIVE on, FEAT-006). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> purse(Fixture f, long teamId) {
        Map<String, Object> team =
                TeamTestHelper.getTeam(f.id(), teamId).then().statusCode(200).extract().path("$");
        Map<String, Object> purse = (Map<String, Object>) team.get("purse");
        assertThat(purse).as("purse of team %d", teamId).isNotNull();
        return purse;
    }

    static void assertPurse(Fixture f, long teamId, long spent, long remaining, int squadSize) {
        Map<String, Object> purse = purse(f, teamId);
        assertThat(((Number) purse.get("spent")).longValue()).as("spent").isEqualTo(spent);
        assertThat(((Number) purse.get("remaining")).longValue()).as("remaining").isEqualTo(remaining);
        assertThat(((Number) purse.get("squadSize")).intValue()).as("squadSize").isEqualTo(squadSize);
    }
}
