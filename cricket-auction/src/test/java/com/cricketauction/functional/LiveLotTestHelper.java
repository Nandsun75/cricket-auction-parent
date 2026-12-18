package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Shared HTTP-only helpers, fixtures, and contract assertions for FEAT-007 (Live lot: put up a player,
 * max bid, Unsold and restart). Owned by the functional-tester agent; never imports application classes.
 */
final class LiveLotTestHelper {

    static final long STANDARD_BUDGET = 15_000L;
    static final long STANDARD_MIN_BID = 1_000L;
    static final long STANDARD_INCREMENT = 500L;
    static final int STANDARD_MIN_PLAYERS = 3;
    static final int STANDARD_MAX_PLAYERS = 4;
    static final int STANDARD_TEAM_COUNT = 2;
    static final int STANDARD_PLAYER_COUNT = 7;

    /** Live-state keys from FEAT-007 BR-6 (before FEAT-026). */
    static final List<String> LIVE_STATE_BASE_KEYS = List.of("seq", "auctionStatus", "lot", "teams", "counts");
    /** FEAT-026 API Contract: {@code LiveStateResponse} adds {@code viewers}. */
    static final List<String> LIVE_STATE_KEYS =
            List.of("seq", "auctionStatus", "lot", "teams", "counts", "viewers");
    static final List<String> LOT_KEYS = List.of(
            "lotId",
            "player",
            "openingPrice",
            "currentPrice",
            "leadingTeamId",
            "version",
            "state",
            "openedAt",
            "bids",
            "bidOptions",
            "currentRaise");
    static final List<String> LOT_PLAYER_KEYS = List.of("id", "firstName", "lastName", "role", "photoUrl", "basePrice");
    static final List<String> TEAM_KEYS =
            List.of("teamId", "name", "logoUrl", "remaining", "squadSize", "maxPlayers", "maxBid", "canBid");
    static final List<String> COUNTS_KEYS = List.of("available", "inBidding", "sold", "unsold");

    private static final String[] ROLES = {"BATSMAN", "BOWLER", "ALL_ROUNDER", "WICKET_KEEPER"};
    private static final String OTHER_KEY = "some-other-key-that-is-long-enough-for-hs256-1234567890";

    private LiveLotTestHelper() {}

    // ------------------------------------------------------------------ paths & HTTP calls

    static String lotsPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/lots";
    }

    static String unsoldPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/lots/current/unsold";
    }

    static String liveStatePath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/live/state";
    }

    /** POST .../lots with no body and no Content-Type; {@code null} token sends no Authorization header. */
    static Response putUp(String token, String auctionId) {
        return authed(token).post(lotsPath(auctionId));
    }

    /** POST .../lots/current/unsold with JSON Content-Type and the given body. */
    static Response unsold(String token, String auctionId, Object body) {
        return authed(token).contentType(ContentType.JSON).body(body).post(unsoldPath(auctionId));
    }

    static Response unsold(String token, String auctionId, String lotId, long version) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("lotId", lotId);
        body.put("version", version);
        return unsold(token, auctionId, body);
    }

    /** GET .../live/state; {@code null} token = anonymous public call. */
    static Response getLiveState(String token, String auctionId) {
        return authed(token).get(liveStatePath(auctionId));
    }

    record RawResponse(int statusCode, String contentType, String body) {}

    static RawResponse sendRaw(int port, String method, String path, String contentType, String token, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        String ct = response.headers().firstValue("Content-Type").orElse("");
        return new RawResponse(response.statusCode(), ct, response.body());
    }

    // ------------------------------------------------------------------ forged tokens

    static String wrongKeyToken(String realToken) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String iss = FunctionalTestSupport.jwtPayload(realToken).str("iss");
        String sub = FunctionalTestSupport.jwtPayload(realToken).str("sub");
        return signedJwt(
                OTHER_KEY,
                "{\"sub\":\"" + sub + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss + "\",\"iat\":" + now
                        + ",\"exp\":" + (now + 600) + "}");
    }

    static String wrongIssuerToken(String realToken) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String sub = FunctionalTestSupport.jwtPayload(realToken).str("sub");
        return signedJwt(
                FunctionalTestSupport.JWT_SECRET,
                "{\"sub\":\"" + sub + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"wrong-issuer\",\"iat\":" + now
                        + ",\"exp\":" + (now + 600) + "}");
    }

    static String alteredPayloadToken(String realToken) {
        String[] parts = realToken.split("\\.");
        String sub = FunctionalTestSupport.jwtPayload(realToken).str("sub");
        String alteredPayload = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(FunctionalTestSupport.jwtPayload(realToken)
                        .raw()
                        .replace(sub, randomForgedSub())
                        .getBytes(StandardCharsets.UTF_8));
        return parts[0] + "." + alteredPayload + "." + parts[2];
    }

    // ------------------------------------------------------------------ fixtures

    record LiveFixture(
            Setup setup,
            List<Long> playerIds,
            List<String> teamNames,
            long budget,
            long minBid,
            long bidIncrement,
            int minPlayers,
            int maxPlayers) {

        TestUser a() {
            return setup.a();
        }

        String token() {
            return setup.token();
        }

        String id() {
            return setup.auctionId();
        }

        long team(int i) {
            return setup.team(i);
        }

        List<Long> teams() {
            return setup.teams();
        }

        TestUser owner(int i) {
            return setup.owner(i);
        }

        long player(int i) {
            return playerIds.get(i);
        }
    }

    static Map<String, Object> lotAuctionBody(
            long budget,
            long minBid,
            long bidIncrement,
            List<Map<String, Object>> bidSlabs,
            int minPlayers,
            int maxPlayers) {
        Map<String, Object> body = validCreateBody("Live Lot Cup " + letters(6), futureInstant(1, ChronoUnit.DAYS));
        body.put("budgetPerTeam", budget);
        body.put("minBid", minBid);
        body.put("bidIncrement", bidIncrement);
        body.put("minPlayersPerTeam", minPlayers);
        body.put("maxPlayersPerTeam", maxPlayers);
        if (bidSlabs != null && !bidSlabs.isEmpty()) {
            body.put("bidSlabs", bidSlabs);
        }
        return body;
    }

    /** Creates a DRAFT auction with the given settings, accepted teams, and players with the specified base prices. */
    static LiveFixture customDraftFixture(
            TestUser a,
            long budget,
            long minBid,
            long bidIncrement,
            List<Map<String, Object>> bidSlabs,
            int minPlayers,
            int maxPlayers,
            int teamCount,
            List<Long> playerBasePrices) {
        Map<String, Object> body = lotAuctionBody(budget, minBid, bidIncrement, bidSlabs, minPlayers, maxPlayers);
        String auctionId = createAuctionId(a.accessToken(), body);

        List<TestUser> owners = new ArrayList<>();
        List<Long> teamIds = new ArrayList<>();
        List<String> teamNames = new ArrayList<>();
        for (int i = 0; i < teamCount; i++) {
            TestUser owner = freshOwner();
            String name = "Team " + (i + 1) + " " + letters(5);
            long teamId = createTeamId(a.accessToken(), auctionId, name, owner.phone());
            accept(owner.accessToken(), auctionId, teamId).then().statusCode(200);
            owners.add(owner);
            teamIds.add(teamId);
            teamNames.add(name);
        }

        List<Long> playerIds = new ArrayList<>();
        for (int i = 0; i < playerBasePrices.size(); i++) {
            String first = "Player" + (i + 1) + letters(3);
            String last = "Last" + (i + 1);
            String role = ROLES[i % ROLES.length];
            long playerId = createPlayerId(
                    a.accessToken(), auctionId, validPlayerWithoutPhone(first, last, role, playerBasePrices.get(i)));
            playerIds.add(playerId);
        }

        Setup setup = new Setup(a, auctionId, owners, teamIds);
        return new LiveFixture(setup, playerIds, teamNames, budget, minBid, bidIncrement, minPlayers, maxPlayers);
    }

    static LiveFixture customLiveFixture(
            TestUser a,
            long budget,
            long minBid,
            long bidIncrement,
            List<Map<String, Object>> bidSlabs,
            int minPlayers,
            int maxPlayers,
            int teamCount,
            List<Long> playerBasePrices) {
        LiveFixture f = customDraftFixture(
                a, budget, minBid, bidIncrement, bidSlabs, minPlayers, maxPlayers, teamCount, playerBasePrices);
        start(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    /** Standard FEAT-007 DRAFT fixture: budget 15,000, minBid 1,000, inc 500, min 3, max 4, 2 teams, 7 players (no base price). */
    static LiveFixture standardDraftFixture(TestUser a) {
        return customDraftFixture(
                a,
                STANDARD_BUDGET,
                STANDARD_MIN_BID,
                STANDARD_INCREMENT,
                null,
                STANDARD_MIN_PLAYERS,
                STANDARD_MAX_PLAYERS,
                STANDARD_TEAM_COUNT,
                Collections.nCopies(STANDARD_PLAYER_COUNT, null));
    }

    static LiveFixture standardDraftFixture() {
        return standardDraftFixture(freshAuctioneer());
    }

    /** Standard FEAT-007 LIVE fixture (AC-1). */
    static LiveFixture standardLiveFixture(TestUser a) {
        LiveFixture f = standardDraftFixture(a);
        start(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    static LiveFixture standardLiveFixture() {
        return standardLiveFixture(freshAuctioneer());
    }

    /** Standard FEAT-007 COMPLETED fixture. */
    static LiveFixture standardCompletedFixture() {
        LiveFixture f = standardLiveFixture();
        complete(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    // ------------------------------------------------------------------ extractors

    static Map<String, Object> stateMap(Response response) {
        return response.path("$");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> lotOf(Map<String, Object> state) {
        return (Map<String, Object>) state.get("lot");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> lotPlayerOf(Map<String, Object> state) {
        return (Map<String, Object>) lotOf(state).get("player");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> teamsOf(Map<String, Object> state) {
        return (List<Map<String, Object>>) state.get("teams");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> countsOf(Map<String, Object> state) {
        return (Map<String, Object>) state.get("counts");
    }

    static String lotIdOf(Map<String, Object> state) {
        return (String) lotOf(state).get("lotId");
    }

    static long lotPlayerIdOf(Map<String, Object> state) {
        return ((Number) lotPlayerOf(state).get("id")).longValue();
    }

    static long seqOf(Map<String, Object> state) {
        return ((Number) state.get("seq")).longValue();
    }

    /** FEAT-026: the {@code viewers} count of a live state (GET /live/state or SSE snapshot). */
    static int viewersOf(Map<String, Object> state) {
        assertThat(state).containsKey("viewers");
        Object viewers = state.get("viewers");
        assertThat(viewers).as("viewers must be an integer").isInstanceOfAny(Integer.class, Long.class);
        return ((Number) viewers).intValue();
    }

    /**
     * FEAT-026: a copy of a live state without {@code viewers}. Two reads of the live state taken with a different
     * number of open streams (e.g. GET /live/state before a stream opens and that stream's snapshot) legitimately
     * differ only in {@code viewers}; everything else must still be identical.
     */
    static Map<String, Object> withoutViewers(Map<String, Object> state) {
        Map<String, Object> copy = new LinkedHashMap<>(state);
        copy.remove("viewers");
        return copy;
    }

    // ------------------------------------------------------------------ contract assertions

    static void assertValidUuid(String lotId) {
        assertThat(lotId).isNotBlank();
        UUID parsed = UUID.fromString(lotId);
        assertThat(parsed.toString()).isEqualTo(lotId);
    }

    static void assertLiveStateEnvelope(Map<String, Object> state, String expectedAuctionStatus) {
        assertThat(state).containsOnlyKeys(LIVE_STATE_KEYS);
        assertThat(state.get("seq")).isInstanceOf(Number.class);
        assertThat(((Number) state.get("seq")).longValue()).isGreaterThanOrEqualTo(0L);
        assertThat(state.get("auctionStatus")).isEqualTo(expectedAuctionStatus);
        assertThat(viewersOf(state)).as("viewers (FEAT-026 BR-4: never negative)").isGreaterThanOrEqualTo(0);
    }

    static void assertCounts(Map<String, Object> state, int available, int inBidding, int sold, int unsold) {
        Map<String, Object> counts = countsOf(state);
        assertThat(counts).containsOnlyKeys(COUNTS_KEYS);
        assertThat(((Number) counts.get("available")).intValue()).isEqualTo(available);
        assertThat(((Number) counts.get("inBidding")).intValue()).isEqualTo(inBidding);
        assertThat(((Number) counts.get("sold")).intValue()).isEqualTo(sold);
        assertThat(((Number) counts.get("unsold")).intValue()).isEqualTo(unsold);
    }

    static void assertTeamsUniform(
            Map<String, Object> state,
            List<Long> expectedTeamIds,
            List<String> expectedTeamNames,
            long expectedRemaining,
            int expectedSquadSize,
            int expectedMaxPlayers,
            Long expectedMaxBid,
            Boolean expectedCanBid) {
        List<Map<String, Object>> teams = teamsOf(state);
        assertThat(teams).hasSize(expectedTeamIds.size());
        for (int i = 0; i < expectedTeamIds.size(); i++) {
            Map<String, Object> team = teams.get(i);
            assertThat(team).containsOnlyKeys(TEAM_KEYS);
            assertThat(((Number) team.get("teamId")).longValue()).isEqualTo(expectedTeamIds.get(i));
            if (expectedTeamNames != null) {
                assertThat(team.get("name")).isEqualTo(expectedTeamNames.get(i));
            }
            assertThat(((Number) team.get("remaining")).longValue()).isEqualTo(expectedRemaining);
            assertThat(((Number) team.get("squadSize")).intValue()).isEqualTo(expectedSquadSize);
            assertThat(((Number) team.get("maxPlayers")).intValue()).isEqualTo(expectedMaxPlayers);
            if (expectedMaxBid == null) {
                assertThat(team.get("maxBid")).isNull();
            } else {
                assertThat(((Number) team.get("maxBid")).longValue()).isEqualTo(expectedMaxBid);
            }
            if (expectedCanBid == null) {
                assertThat(team.get("canBid")).isNull();
            } else {
                assertThat(team.get("canBid")).isEqualTo(expectedCanBid);
            }
        }
    }

    /** Asserts exact BR-6 shape for an open lot before any bids have been placed. */
    @SuppressWarnings("unchecked")
    static void assertOpenLotBeforeBids(
            Map<String, Object> state,
            long expectedOpeningPrice,
            List<Long> expectedBidOptions,
            long expectedCurrentRaise,
            LiveFixture fixture,
            long expectedMaxBid,
            boolean expectedCanBid,
            int available,
            int inBidding,
            int sold,
            int unsold) {
        assertLiveStateEnvelope(state, "LIVE");

        Map<String, Object> lot = lotOf(state);
        assertThat(lot).isNotNull().containsOnlyKeys(LOT_KEYS);
        assertValidUuid((String) lot.get("lotId"));

        Map<String, Object> player = lotPlayerOf(state);
        assertThat(player).isNotNull().containsOnlyKeys(LOT_PLAYER_KEYS);
        assertThat(((Number) player.get("id")).longValue()).isIn(fixture.playerIds());
        assertThat((String) player.get("firstName")).isNotBlank();
        assertThat((String) player.get("role")).isIn((Object[]) ROLES);

        assertThat(((Number) lot.get("openingPrice")).longValue()).isEqualTo(expectedOpeningPrice);
        assertThat(lot.get("currentPrice")).isNull();
        assertThat(lot.get("leadingTeamId")).isNull();
        assertThat(((Number) lot.get("version")).longValue()).isEqualTo(0L);
        assertThat(lot.get("state")).isEqualTo("OPEN");
        String openedAt = (String) lot.get("openedAt");
        assertThat(openedAt).endsWith("Z");
        Instant.parse(openedAt);
        assertThat((List<?>) lot.get("bids")).isEmpty();
        List<Long> actualOptions = ((List<Number>) lot.get("bidOptions"))
                .stream()
                .map(Number::longValue)
                .toList();
        assertThat(actualOptions).isEqualTo(expectedBidOptions);
        assertThat(((Number) lot.get("currentRaise")).longValue()).isEqualTo(expectedCurrentRaise);

        assertTeamsUniform(
                state,
                fixture.teams(),
                fixture.teamNames(),
                fixture.budget(),
                0,
                fixture.maxPlayers(),
                expectedMaxBid,
                expectedCanBid);
        assertCounts(state, available, inBidding, sold, unsold);
    }

    /** Asserts exact BR-6 shape when no lot is open (lot = null, maxBid = null, canBid = null). */
    static void assertNoOpenLotState(
            Map<String, Object> state,
            String expectedAuctionStatus,
            LiveFixture fixture,
            int available,
            int inBidding,
            int sold,
            int unsold) {
        assertLiveStateEnvelope(state, expectedAuctionStatus);
        assertThat(state.get("lot")).isNull();
        assertTeamsUniform(
                state,
                fixture.teams(),
                fixture.teamNames(),
                fixture.budget(),
                0,
                fixture.maxPlayers(),
                null,
                null);
        assertCounts(state, available, inBidding, sold, unsold);
    }

    /**
     * Asserts a 409 problem response carrying the live state extension member {@code state} (Q43 / BR-5 / BR-10),
     * and returns that embedded {@code state} map for further assertions.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> assertConflictWithState(Response response, String expectedErrorCode) {
        assertProblem(response, 409, expectedErrorCode);
        Object rawState = response.path("state");
        assertThat(rawState).as("409 %s must carry live state extension member", expectedErrorCode).isInstanceOf(Map.class);
        Map<String, Object> state = (Map<String, Object>) rawState;
        assertThat(state).containsOnlyKeys(LIVE_STATE_KEYS);
        return state;
    }

    static void assertNoFullPhones(Response response, LiveFixture fixture, TestUser... extraUsers) {
        String raw = response.asString();
        assertThat(raw).doesNotContain(fixture.a().phone());
        for (TestUser owner : fixture.setup().owners()) {
            assertThat(raw).doesNotContain(owner.phone());
        }
        for (TestUser u : extraUsers) {
            assertThat(raw).doesNotContain(u.phone());
        }
    }
}
