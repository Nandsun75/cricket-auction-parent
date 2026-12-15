package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.playersPath;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers and fixtures for FEAT-010 (Complete auction, LIVE -> COMPLETED, and COMPLETED locks).
 * Owned by the functional-tester agent; never imports application classes.
 * <p>
 * Every test that starts an auction registers a fresh auctioneer (BR-12), logs in once, and reuses that single
 * access token across requests (including concurrent calls).
 */
final class CompleteAuctionTestHelper {

    static final List<String> COMPLETED_TIMING_KEYS = List.of("scheduledStartAt", "startedAt", "completedAt");

    private CompleteAuctionTestHelper() {}

    // ---------------------------------------------------------------- paths and calls

    static String completePath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/complete";
    }

    /** POST .../complete with no body and no Content-Type; {@code null} token sends no Authorization header. */
    static Response complete(String token, String auctionId) {
        return authed(token).post(completePath(auctionId));
    }

    /** GET .../players filtered by one or more status values; {@code null} token = anonymous. */
    static Response listPlayersByStatus(String token, String auctionId, String... statuses) {
        RequestSpecification spec = authed(token);
        for (String status : statuses) {
            spec.queryParam("status", status);
        }
        return spec.get(playersPath(auctionId));
    }

    static Instant instant(Response response, String path) {
        return Instant.parse(response.path(path));
    }

    // ---------------------------------------------------------------- fixtures

    /**
     * A LIVE or COMPLETED auction built from the FEAT-010 fixture definition: budget 100,000, minBid 1,000,
     * increment 500, min = max = 2, 2 accepted teams T1 (O1) and T2 (O2), and 4 players (P1 with basePrice 2,000,
     * P2-P4 without).
     */
    record Fixture(Setup setup, Map<String, Object> createBody, List<Long> playerIds) {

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

        TestUser owner(int i) {
            return setup.owner(i);
        }

        long player(int i) {
            return playerIds.get(i);
        }

        long version() {
            return ((Number) view(null, id()).path("version")).longValue();
        }
    }

    /** Builds the FEAT-010 DRAFT auction (2 accepted teams, P1 with basePrice 2,000 and P2-P4 without). */
    static Fixture draftFixture(TestUser a, long daysAhead) {
        Map<String, Object> body = auctionBody(2, 2, daysAhead);
        String auctionId = createAuctionId(a.accessToken(), body);
        Setup setup = fill(a, auctionId, 2, 0);
        long p1 = createPlayerId(
                a.accessToken(), auctionId, validPlayerWithoutPhone("Arjun" + letters(3), "Mehta", "BATSMAN", 2_000L));
        long p2 = createPlayerId(
                a.accessToken(), auctionId, validPlayerWithoutPhone("Vikram" + letters(3), "Nair", "BOWLER", null));
        long p3 = createPlayerId(
                a.accessToken(),
                auctionId,
                validPlayerWithoutPhone("Karan" + letters(3), "Joshi", "ALL_ROUNDER", null));
        long p4 = createPlayerId(
                a.accessToken(),
                auctionId,
                validPlayerWithoutPhone("Dev" + letters(3), "Patel", "WICKET_KEEPER", null));
        return new Fixture(setup, body, List.of(p1, p2, p3, p4));
    }

    static Fixture draftFixture(TestUser a) {
        return draftFixture(a, 1);
    }

    static Fixture draftFixture() {
        return draftFixture(freshAuctioneer());
    }

    /** Starts the FEAT-010 fixture auction (expects 200 LIVE). */
    static Fixture liveFixture(TestUser a, long daysAhead) {
        Fixture f = draftFixture(a, daysAhead);
        start(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    static Fixture liveFixture(TestUser a) {
        return liveFixture(a, 1);
    }

    static Fixture liveFixture() {
        return liveFixture(freshAuctioneer());
    }

    /** Starts and completes the FEAT-010 fixture auction (expects 200 COMPLETED). */
    static Fixture completedFixture(TestUser a, long daysAhead) {
        Fixture f = liveFixture(a, daysAhead);
        complete(f.token(), f.id()).then().statusCode(200);
        return f;
    }

    static Fixture completedFixture(TestUser a) {
        return completedFixture(a, 1);
    }

    static Fixture completedFixture() {
        return completedFixture(freshAuctioneer());
    }

    // ---------------------------------------------------------------- assertions

    /** Asserts the COMPLETED auction shape required by BR-6 and AC-1 (Complete response and GET alike). */
    static void assertCompletedShape(Map<String, Object> auction, boolean canManage) {
        assertThat(auction.get("status")).isEqualTo("COMPLETED");
        @SuppressWarnings("unchecked")
        Map<String, Object> timing = (Map<String, Object>) auction.get("timing");
        assertThat(timing).containsOnlyKeys(COMPLETED_TIMING_KEYS);
        assertThat(timing.get("scheduledStartAt")).isNotNull();
        assertThat(timing.get("startedAt")).isNotNull();
        assertThat(timing.get("completedAt")).isNotNull();
        assertThat(auction).doesNotContainKeys("startReadiness", "actionItems", "startedEarly");
        assertThat(auction).containsKey("bidSlabs");
        assertThat(auction.get("canManage")).isEqualTo(canManage);
    }

    static void assertStillLive(String auctionId, long versionBefore) {
        Response viewed = view(null, auctionId);
        assertThat((String) viewed.path("status")).isEqualTo("LIVE");
        assertThat(((Number) viewed.path("version")).longValue()).isEqualTo(versionBefore);
    }
}
