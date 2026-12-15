package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.body;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertRefused;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.eligible;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.notEnoughPlayers;
import static com.cricketauction.functional.StartAuctionTestHelper.playersDetailReduceMin;
import static com.cricketauction.functional.StartAuctionTestHelper.setup;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 AC-3, AC-4, AC-5, AC-11, AC-12 and BR-6, BR-7: a successful Start (early and delayed), the LIVE view
 * for the owner, another user, a team owner and anonymous callers, the R boundary and a restart after fixing m.
 */
@Tag("FEAT-008")
class FEAT008StartFT extends FunctionalTestBase {

    private static final List<String> LIVE_TIMING_KEYS = List.of("scheduledStartAt", "startedAt");

    private static Instant instant(Response response, String path) {
        return Instant.parse(response.path(path));
    }

    /** The LIVE shape of BR-7 / AC-5 (start response and GET alike, apart from startedEarly). */
    private static void assertLiveShape(Map<String, Object> auction, boolean canManage) {
        assertThat(auction.get("status")).isEqualTo("LIVE");
        @SuppressWarnings("unchecked")
        Map<String, Object> timing = (Map<String, Object>) auction.get("timing");
        assertThat(timing).containsOnlyKeys(LIVE_TIMING_KEYS);
        assertThat(timing.get("startedAt")).isNotNull();
        assertThat(auction).doesNotContainKey("startReadiness").doesNotContainKey("actionItems");
        assertThat(auction.get("canManage")).isEqualTo(canManage);
    }

    // ---------------------------------------------------------------- AC-3 started early

    @Test
    @Tag("AC-3")
    @Tag("BR-6")
    void startBeforeTheScheduledTimeGoesLiveEarlyAndBumpsTheVersion() {
        Setup s = eligible();
        Response before = view(s.token(), s.auctionId());
        long version = ((Number) before.path("version")).longValue();
        Instant scheduled = instant(before, "timing.scheduledStartAt");

        Instant sentAt = Instant.now();
        Response started = start(s.token(), s.auctionId());
        Instant receivedAt = Instant.now();

        started.then().statusCode(200);
        Map<String, Object> startBody = body(started);
        assertLiveShape(startBody, true);
        assertThat(startBody.get("startedEarly")).isEqualTo(true);
        assertThat(((Number) startBody.get("version")).longValue()).isEqualTo(version + 1);
        assertThat(startBody.get("id")).isEqualTo(s.auctionId());
        assertThat(instant(started, "timing.scheduledStartAt")).isEqualTo(scheduled);
        Instant startedAt = instant(started, "timing.startedAt");
        // server time of the call (same machine; one second of slack for rounding)
        assertThat(startedAt).isBetween(sentAt.minusSeconds(1), receivedAt.plusSeconds(1));
        assertThat(startedAt).isBefore(scheduled);

        // The GET agrees and never carries startedEarly (BR-6: only in the start response)
        Response viewed = view(s.token(), s.auctionId());
        assertLiveShape(body(viewed), true);
        assertThat(body(viewed)).doesNotContainKey("startedEarly");
        assertThat(instant(viewed, "timing.startedAt")).isEqualTo(startedAt);
        assertThat(((Number) viewed.path("version")).longValue()).isEqualTo(version + 1);
    }

    // ---------------------------------------------------------------- AC-4 delayed

    @Test
    @Tag("AC-4")
    @Tag("BR-6")
    void startAfterTheScheduledTimeIsNotEarly() {
        TestUser a = freshAuctioneer();
        Instant scheduled = Instant.now().plusSeconds(4).truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> create = auctionBody(2, 2, 1);
        create.put("scheduledStartAt", scheduled.toString());
        String auctionId = createAuctionId(a.accessToken(), create);
        Setup s = fill(a, auctionId, 2, 4);

        while (!Instant.now().isAfter(scheduled.plusMillis(1500))) {
            FunctionalTestSupport.sleepMillis(200);
        }
        Response draft = view(s.token(), s.auctionId());
        assertThat((Boolean) draft.path("timing.delayed")).isTrue();

        Response started = start(s.token(), s.auctionId());
        started.then().statusCode(200);
        assertLiveShape(body(started), true);
        assertThat((Boolean) started.path("startedEarly")).isFalse();
        assertThat(instant(started, "timing.startedAt")).isAfter(scheduled);
        assertThat(instant(started, "timing.scheduledStartAt")).isEqualTo(scheduled);
    }

    // ---------------------------------------------------------------- AC-5 LIVE view

    @Test
    @Tag("AC-5")
    @Tag("BR-7")
    void liveAuctionViewHasOnlyLiveTimingForEveryCaller() {
        Setup s = eligible();
        start(s.token(), s.auctionId()).then().statusCode(200);
        TestUser b = registerUserAccount("Bala", "Murthy");

        assertLiveShape(body(view(s.token(), s.auctionId())), true);
        assertLiveShape(body(view(null, s.auctionId())), false);
        assertLiveShape(body(view(b.accessToken(), s.auctionId())), false);
        assertLiveShape(body(view(s.owner(0).accessToken(), s.auctionId())), false);
        for (String token : Arrays.asList(s.token(), null, b.accessToken(), s.owner(0).accessToken())) {
            assertThat(body(view(token, s.auctionId()))).doesNotContainKey("startedEarly");
        }

        // A's list item: LIVE, no actionItems, startedAt as in timing
        Response listed = list(s.token());
        listed.then().statusCode(200);
        Map<String, Object> item = findItem(listed, s.auctionId());
        assertThat(item).isNotNull();
        assertThat(item.get("status")).isEqualTo("LIVE");
        assertThat(item).doesNotContainKey("actionItems").doesNotContainKey("startReadiness");
        assertThat(item.get("startedAt")).isEqualTo(view(null, s.auctionId()).path("timing.startedAt"));

        // The team owner's list item has no actionItems either
        Map<String, Object> ownerItem = findItem(list(s.owner(0).accessToken()), s.auctionId());
        assertThat(ownerItem).isNotNull();
        assertThat(ownerItem.get("status")).isEqualTo("LIVE");
        assertThat(ownerItem).doesNotContainKey("actionItems");
    }

    // ---------------------------------------------------------------- AC-11 boundary

    @Test
    @Tag("AC-11")
    void sevenPlayersAreOneShortAndEightAreEnough() {
        Setup s = setup(3, 5, 2, 7);
        long version = auctionVersion(s.auctionId());
        // R = (2 - 1) * 5 + 3 = 8; Y = 7 - 5 = 2
        assertRefused(
                start(s.token(), s.auctionId()),
                s.auctionId(),
                version,
                playersDetailReduceMin(1, 2),
                List.of(notEnoughPlayers(2, 7, 8, 2, null, null)));

        addPlayers(s.token(), s.auctionId(), 1);
        start(s.token(), s.auctionId()).then().statusCode(200);
    }

    @Test
    @Tag("AC-11")
    @Tag("EDGE")
    void moreThanEnoughPlayersAlsoStarts() {
        Setup s = setup(3, 5, 2, 9);
        start(s.token(), s.auctionId()).then().statusCode(200);
    }

    @Test
    @Tag("AC-11")
    @Tag("EDGE")
    void deletingAPlayerBelowTheMinimumBlocksStartAgain() {
        Setup s = setup(3, 5, 2, 8);
        List<Map<String, Object>> players = PlayerTestHelper.listPlayers(s.token(), s.auctionId()).path("$");
        Object playerId = players.get(0).get("id");
        PlayerTestHelper.deletePlayer(s.token(), s.auctionId(), playerId).then().statusCode(204);

        Response refused = start(s.token(), s.auctionId());
        assertProblem(refused, 409, "START_PRECONDITIONS_NOT_MET");
        assertThat((Integer) refused.path("violations[0].players")).isEqualTo(7);
        assertThat((Integer) refused.path("violations[0].playersToAdd")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- AC-12 fix and restart

    @Test
    @Tag("AC-12")
    void lowerTheMinimumAsSuggestedThenStart() {
        TestUser a = freshAuctioneer();
        Map<String, Object> create = auctionBody(4, 5, 1);
        String auctionId = createAuctionId(a.accessToken(), create);
        Setup s = fill(a, auctionId, 3, 12);

        Response refused = start(s.token(), s.auctionId());
        assertProblem(refused, 409, "START_PRECONDITIONS_NOT_MET");
        assertThat((Integer) refused.path("violations[0].suggestedMinPlayersPerTeam")).isEqualTo(2);

        Map<String, Object> edit = editBody(create, auctionVersion(auctionId));
        edit.put("minPlayersPerTeam", 2);
        putAuction(a.accessToken(), auctionId, edit).then().statusCode(200);

        Response started = start(s.token(), s.auctionId());
        started.then().statusCode(200);
        assertThat((String) started.path("status")).isEqualTo("LIVE");
        assertThat((Integer) started.path("minPlayersPerTeam")).isEqualTo(2);
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void addingTheMissingPlayersInsteadAlsoLetsItStart() {
        Setup s = setup(4, 5, 3, 12);
        Response refused = start(s.token(), s.auctionId());
        assertThat((String) refused.path("detail")).isEqualTo(playersDetailReduceMin(2, 2));
        addPlayers(s.token(), s.auctionId(), 2);
        start(s.token(), s.auctionId()).then().statusCode(200);
    }
}
