package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Shared HTTP-only helpers for FEAT-008 (Start auction, DRAFT → LIVE, and the LIVE edit matrix). Owned by the
 * functional-tester agent; never imports application classes. Every test that starts an auction registers a fresh
 * auctioneer (BR-11); every fixture team has a registered owner who accepts unless the test says otherwise.
 */
final class StartAuctionTestHelper {

    private StartAuctionTestHelper() {}

    // ---------------------------------------------------------------- paths and calls

    static String startPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/start";
    }

    /** POST …/start with no body and no Content-Type; {@code null} token sends no Authorization header. */
    static Response start(String token, String auctionId) {
        return OwnerInvitationTestHelper.authed(token).post(startPath(auctionId));
    }

    /** GET of the auction; {@code null} token = anonymous. */
    static Response view(String token, String auctionId) {
        Response response = OwnerInvitationTestHelper.get(token, auctionId);
        response.then().statusCode(200);
        return response;
    }

    static String status(String auctionId) {
        return view(null, auctionId).path("status");
    }

    static long auctionVersion(String auctionId) {
        return ((Number) view(null, auctionId).path("version")).longValue();
    }

    // ---------------------------------------------------------------- fixtures

    /** A fresh auctioneer (BR-11: one per test that starts an auction). */
    static TestUser freshAuctioneer() {
        return registerUserAccount("Asha", "Rao");
    }

    static TestUser freshOwner() {
        return registerUserAccount("Owner" + letters(4), "Kumar");
    }

    /** A DRAFT auction and its teams. */
    record Setup(TestUser a, String auctionId, List<TestUser> owners, List<Long> teams) {

        String token() {
            return a.accessToken();
        }

        long team(int i) {
            return teams.get(i);
        }

        TestUser owner(int i) {
            return owners.get(i);
        }
    }

    /** A DRAFT auction of {@code a} (m, M, start in 1 day) with {@code teamCount} accepted teams and {@code players}. */
    static Setup setup(TestUser a, int m, int maxPerTeam, int teamCount, int players) {
        String auctionId = OwnerInvitationTestHelper.createAuction(a, m, maxPerTeam);
        return fill(a, auctionId, teamCount, players);
    }

    static Setup setup(int m, int maxPerTeam, int teamCount, int players) {
        return setup(freshAuctioneer(), m, maxPerTeam, teamCount, players);
    }

    /** Adds {@code teamCount} teams whose fresh owners accept, then {@code players} players. */
    static Setup fill(TestUser a, String auctionId, int teamCount, int players) {
        List<TestUser> owners = new ArrayList<>();
        List<Long> teams = new ArrayList<>();
        for (int i = 0; i < teamCount; i++) {
            TestUser owner = freshOwner();
            long teamId = addTeam(a, auctionId, owner);
            accept(owner.accessToken(), auctionId, teamId).then().statusCode(200);
            owners.add(owner);
            teams.add(teamId);
        }
        addPlayers(a.accessToken(), auctionId, players);
        return new Setup(a, auctionId, owners, teams);
    }

    /** Adds a team owned by {@code owner}; the owner is left PENDING. */
    static long addTeam(TestUser a, String auctionId, TestUser owner) {
        return createTeamId(a.accessToken(), auctionId, "Team " + letters(8), owner.phone());
    }

    /**
     * An eligible DRAFT auction: m = M = 2, two accepted teams and four players (R = 4). Starting {@code daysAhead}
     * days from now.
     */
    static Setup eligible(TestUser a, long daysAhead) {
        String auctionId = OwnerInvitationTestHelper.createAuction(a, 2, 2, daysAhead);
        return fill(a, auctionId, 2, 4);
    }

    static Setup eligible(TestUser a) {
        return eligible(a, 1);
    }

    static Setup eligible() {
        return eligible(freshAuctioneer());
    }

    /** An eligible auction of a fresh auctioneer that has been started (200). */
    static Setup live() {
        Setup s = eligible();
        start(s.token(), s.auctionId()).then().statusCode(200);
        return s;
    }

    static Map<String, Object> auctionBodyFor(int m, int maxPerTeam) {
        return auctionBody(m, maxPerTeam, 1);
    }

    // ---------------------------------------------------------------- expected violations

    static Map<String, Object> notEnoughTeams(int teams) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", "NOT_ENOUGH_TEAMS");
        m.put("teams", teams);
        m.put("requiredTeams", 2);
        m.put("teamsToAdd", 2 - teams);
        return m;
    }

    static Map<String, Object> ownersNotAccepted(int pending, int rejected) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", "TEAM_OWNERS_NOT_ACCEPTED");
        m.put("pending", pending);
        m.put("rejected", rejected);
        return m;
    }

    static Map<String, Object> notEnoughPlayers(
            int teams, int players, int required, Integer suggestedMin, Integer suggestedMax, Integer suggestedBoth) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", "NOT_ENOUGH_PLAYERS");
        m.put("teams", teams);
        m.put("players", players);
        m.put("requiredPlayers", required);
        m.put("playersToAdd", required - players);
        m.put("suggestedMinPlayersPerTeam", suggestedMin);
        m.put("suggestedMaxPlayersPerTeam", suggestedMax);
        m.put("suggestedMinAndMaxPlayersPerTeam", suggestedBoth);
        return m;
    }

    static String teamsDetail(int teamsToAdd) {
        return "Auction can't be started: add " + teamsToAdd + " more team(s), at least 2 teams are required";
    }

    static String ownersDetail(int notAccepted) {
        return "Auction can't be started: " + notAccepted + " team owner(s) have not accepted";
    }

    static String playersDetail(int playersToAdd) {
        return "Auction can't be started with available players: add " + playersToAdd + " players";
    }

    static String playersDetailReduceMin(int playersToAdd, int min) {
        return playersDetail(playersToAdd) + " or reduce min players per team to " + min;
    }

    static String playersDetailReduceMax(int playersToAdd, int max) {
        return playersDetail(playersToAdd) + " or reduce max players per team to " + max;
    }

    static String playersDetailSetBoth(int playersToAdd, int both) {
        return playersDetail(playersToAdd) + " or set min and max players per team to " + both;
    }

    /**
     * Asserts 409 START_PRECONDITIONS_NOT_MET with exactly {@code expected} violations (each with exactly the
     * contract's keys), the given detail, and that the auction is still DRAFT at the same version.
     */
    static void assertRefused(
            Response response, String auctionId, long versionBefore, String detail, List<Map<String, Object>> expected) {
        assertProblem(response, 409, "START_PRECONDITIONS_NOT_MET");
        assertThat((String) response.path("detail")).isEqualTo(detail);
        List<Map<String, Object>> violations = response.path("violations");
        assertThat(violations).isEqualTo(expected);
        assertStillDraft(auctionId, versionBefore);
    }

    static void assertStillDraft(String auctionId, long versionBefore) {
        Response viewed = view(null, auctionId);
        assertThat((String) viewed.path("status")).isEqualTo("DRAFT");
        assertThat(((Number) viewed.path("version")).longValue()).isEqualTo(versionBefore);
    }

    static void assertProblem(Response response, int status, String errorCode) {
        assertThat(response.statusCode()).as("status of %s", response.asString()).isEqualTo(status);
        assertThat(response.contentType()).startsWith("application/problem+json");
        assertThat((String) response.path("errorCode")).isEqualTo(errorCode);
        assertThat((Object) response.path("requestId")).isNotNull();
    }

    // ---------------------------------------------------------------- concurrency

    /** Runs the calls at the same moment (one latch) and returns their responses in order. */
    @SafeVarargs
    static List<Response> together(Callable<Response>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Response>> futures = new ArrayList<>();
            for (Callable<Response> call : calls) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return call.call();
                }));
            }
            go.countDown();
            List<Response> responses = new ArrayList<>();
            for (Future<Response> f : futures) {
                responses.add(f.get(60, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }
}
