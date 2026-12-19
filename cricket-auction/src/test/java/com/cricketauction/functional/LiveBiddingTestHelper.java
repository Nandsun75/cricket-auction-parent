package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.LiveLotTestHelper.LIVE_STATE_BASE_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.LOT_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.LOT_PLAYER_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.TEAM_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.assertValidUuid;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerOf;
import static com.cricketauction.functional.LiveLotTestHelper.teamsOf;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.PlayerTestHelper.playersPath;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers and contract assertions for FEAT-023 (Live bids and Sold).
 * Owned by the functional-tester agent; never imports application classes.
 */
final class LiveBiddingTestHelper {

    static final List<String> BID_ENTRY_KEYS = List.of("seq", "teamId", "amount", "at");
    static final List<String> SALE_RESPONSE_KEYS = List.of("sale", "purse");
    static final List<String> SALE_KEYS = List.of("playerId", "teamId", "price", "soldAt", "bidCount");
    static final List<String> PURSE_KEYS = List.of("budget", "spent", "remaining", "squadSize", "maxPlayers");

    private LiveBiddingTestHelper() {}

    // ------------------------------------------------------------------ paths & HTTP calls

    static String bidsPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/lots/current/bids";
    }

    static String soldPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/lots/current/sold";
    }

    static Response bid(String token, String auctionId, Object body) {
        return authed(token).contentType(ContentType.JSON).body(body).post(bidsPath(auctionId));
    }

    static Response bid(String token, String auctionId, String lotId, long version, long amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("lotId", lotId);
        body.put("version", version);
        body.put("amount", amount);
        return bid(token, auctionId, body);
    }

    static Response sold(String token, String auctionId, Object body) {
        return authed(token).contentType(ContentType.JSON).body(body).post(soldPath(auctionId));
    }

    static Response sold(String token, String auctionId, String lotId, long version) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("lotId", lotId);
        body.put("version", version);
        return sold(token, auctionId, body);
    }

    static Response listPlayersBySoldTeamId(String token, String auctionId, long soldTeamId) {
        return authed(token).queryParam("soldTeamId", soldTeamId).get(playersPath(auctionId));
    }

    // ------------------------------------------------------------------ extractors

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> bidsOf(Map<String, Object> state) {
        return (List<Map<String, Object>>) lotOf(state).get("bids");
    }

    @SuppressWarnings("unchecked")
    static List<Long> bidOptionsOf(Map<String, Object> state) {
        return ((List<Number>) lotOf(state).get("bidOptions"))
                .stream()
                .map(Number::longValue)
                .toList();
    }

    static long lotVersionOf(Map<String, Object> state) {
        return ((Number) lotOf(state).get("version")).longValue();
    }

    static long currentRaiseOf(Map<String, Object> state) {
        return ((Number) lotOf(state).get("currentRaise")).longValue();
    }

    static Long currentPriceOf(Map<String, Object> state) {
        Object raw = lotOf(state).get("currentPrice");
        return raw == null ? null : ((Number) raw).longValue();
    }

    static Long leadingTeamIdOf(Map<String, Object> state) {
        Object raw = lotOf(state).get("leadingTeamId");
        return raw == null ? null : ((Number) raw).longValue();
    }

    static Map<String, Object> teamInState(Map<String, Object> state, long teamId) {
        return teamsOf(state).stream()
                .filter(t -> ((Number) t.get("teamId")).longValue() == teamId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("team " + teamId + " not found in live state"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> saleOf(Response response) {
        return (Map<String, Object>) response.path("sale");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> purseOf(Response response) {
        return (Map<String, Object>) response.path("purse");
    }

    // ------------------------------------------------------------------ contract assertions

    /** Asserts the envelope of a 200 bid accepted response ({ accepted: true, ...state }). */
    static Map<String, Object> assertBidAcceptedEnvelope(Response response) {
        response.then().statusCode(200);
        Map<String, Object> body = response.path("$");
        assertThat(body.get("accepted")).isEqualTo(true);
        assertThat(body.get("reason")).isNull();
        for (String key : LIVE_STATE_BASE_KEYS) {
            assertThat(body).containsKey(key);
        }
        for (String key : body.keySet()) {
            // FEAT-026 adds "viewers" to the live state; the bid response may carry it
            assertThat(key).isIn("accepted", "reason", "seq", "auctionStatus", "lot", "teams", "counts", "viewers");
        }
        assertThat(body.get("auctionStatus")).isEqualTo("LIVE");
        assertThat(body.get("seq")).isInstanceOf(Number.class);
        Map<String, Object> lot = lotOf(body);
        assertThat(lot).isNotNull().containsOnlyKeys(LOT_KEYS);
        assertValidUuid((String) lot.get("lotId"));
        assertThat(lotPlayerOf(body)).isNotNull().containsOnlyKeys(LOT_PLAYER_KEYS);
        assertThat(lot.get("state")).isEqualTo("OPEN");
        return body;
    }

    /** Asserts the envelope of a 200 ALREADY_LEADING response ({ accepted: false, reason: "ALREADY_LEADING", ...state }). */
    static Map<String, Object> assertBidAlreadyLeadingEnvelope(Response response) {
        response.then().statusCode(200);
        Map<String, Object> body = response.path("$");
        assertThat(body.get("accepted")).isEqualTo(false);
        assertThat(body.get("reason")).isEqualTo("ALREADY_LEADING");
        for (String key : LIVE_STATE_BASE_KEYS) {
            assertThat(body).containsKey(key);
        }
        for (String key : body.keySet()) {
            // FEAT-026 adds "viewers" to the live state; the bid response may carry it
            assertThat(key).isIn("accepted", "reason", "seq", "auctionStatus", "lot", "teams", "counts", "viewers");
        }
        assertThat(body.get("auctionStatus")).isEqualTo("LIVE");
        return body;
    }

    static void assertBidEntry(Map<String, Object> bidEntry, int expectedSeq, long expectedTeamId, long expectedAmount) {
        assertThat(bidEntry).containsOnlyKeys(BID_ENTRY_KEYS);
        assertThat(((Number) bidEntry.get("seq")).intValue()).isEqualTo(expectedSeq);
        assertThat(((Number) bidEntry.get("teamId")).longValue()).isEqualTo(expectedTeamId);
        assertThat(((Number) bidEntry.get("amount")).longValue()).isEqualTo(expectedAmount);
        String at = (String) bidEntry.get("at");
        assertThat(at).isNotBlank().endsWith("Z");
        Instant.parse(at);
    }

    static void assertTeamLiveState(
            Map<String, Object> state,
            long teamId,
            long expectedRemaining,
            int expectedSquadSize,
            int expectedMaxPlayers,
            Long expectedMaxBid,
            Boolean expectedCanBid) {
        Map<String, Object> team = teamInState(state, teamId);
        assertThat(team).containsOnlyKeys(TEAM_KEYS);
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

    static void assertPurseMap(
            Map<String, Object> purse,
            long expectedBudget,
            long expectedSpent,
            long expectedRemaining,
            int expectedSquadSize,
            int expectedMaxPlayers) {
        assertThat(purse).isNotNull().containsOnlyKeys(PURSE_KEYS);
        assertThat(((Number) purse.get("budget")).longValue()).isEqualTo(expectedBudget);
        assertThat(((Number) purse.get("spent")).longValue()).isEqualTo(expectedSpent);
        assertThat(((Number) purse.get("remaining")).longValue()).isEqualTo(expectedRemaining);
        assertThat(((Number) purse.get("squadSize")).intValue()).isEqualTo(expectedSquadSize);
        assertThat(((Number) purse.get("maxPlayers")).intValue()).isEqualTo(expectedMaxPlayers);
    }

    static Map<String, Object> assertSoldResponse(
            Response response,
            long expectedPlayerId,
            long expectedTeamId,
            long expectedPrice,
            int expectedBidCount,
            long expectedBudget,
            long expectedSpent,
            long expectedRemaining,
            int expectedSquadSize,
            int expectedMaxPlayers) {
        response.then().statusCode(200);
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys(SALE_RESPONSE_KEYS);

        Map<String, Object> sale = saleOf(response);
        assertThat(sale).isNotNull().containsOnlyKeys(SALE_KEYS);
        assertThat(((Number) sale.get("playerId")).longValue()).isEqualTo(expectedPlayerId);
        assertThat(((Number) sale.get("teamId")).longValue()).isEqualTo(expectedTeamId);
        assertThat(((Number) sale.get("price")).longValue()).isEqualTo(expectedPrice);
        assertThat(((Number) sale.get("bidCount")).intValue()).isEqualTo(expectedBidCount);
        String soldAt = (String) sale.get("soldAt");
        assertThat(soldAt).isNotBlank().endsWith("Z");
        Instant.parse(soldAt);

        assertPurseMap(
                purseOf(response),
                expectedBudget,
                expectedSpent,
                expectedRemaining,
                expectedSquadSize,
                expectedMaxPlayers);
        return body;
    }

    /** Extracts only the 5 FEAT-007 live-state keys (not FEAT-026 viewers, which depends on open streams) from a bid 200 response for exact comparison against GET /live/state. */
    static Map<String, Object> liveStateProjection(Map<String, Object> bidResponse) {
        Map<String, Object> projection = new LinkedHashMap<>();
        for (String key : LIVE_STATE_BASE_KEYS) {
            projection.put(key, bidResponse.get(key));
        }
        return projection;
    }
}
