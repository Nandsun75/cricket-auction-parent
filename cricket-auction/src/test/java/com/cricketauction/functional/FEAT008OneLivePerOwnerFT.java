package com.cricketauction.functional;

import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.itemIds;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.eligible;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 BR-2a (one LIVE auction per owner): AC-20 (refused with liveAuctionId, per owner, BR-10 order) and AC-27
 * (LIVE-first list order and status filters).
 */
@Tag("FEAT-008")
class FEAT008OneLivePerOwnerFT extends FunctionalTestBase {

    @Test
    @Tag("AC-20")
    void aSecondAuctionOfTheSameOwnerCannotStartButAnotherOwnersCan() throws Exception {
        TestUser a = freshAuctioneer();
        Setup a1 = eligible(a);
        start(a.accessToken(), a1.auctionId()).then().statusCode(200);
        Setup a2 = eligible(a);
        long a2Version = auctionVersion(a2.auctionId());
        Setup b1 = eligible(freshAuctioneer());

        List<Response> responses = together(
                () -> start(a.accessToken(), a2.auctionId()), () -> start(b1.token(), b1.auctionId()));

        Response refused = responses.get(0);
        assertProblem(refused, 409, "OWNER_HAS_LIVE_AUCTION");
        assertThat((String) refused.path("liveAuctionId")).isEqualTo(a1.auctionId());
        assertStillDraft(a2.auctionId(), a2Version);
        responses.get(1).then().statusCode(200);
        assertThat((String) responses.get(1).path("status")).isEqualTo("LIVE");

        // BR-10: AUCTION_NOT_STARTABLE comes before OWNER_HAS_LIVE_AUCTION.
        assertProblem(start(a.accessToken(), a1.auctionId()), 409, "AUCTION_NOT_STARTABLE");
    }

    @Test
    @Tag("AC-20")
    @Tag("BR-10")
    void ownerHasLiveAuctionComesBeforeTheEligibilityCheck() {
        TestUser a = freshAuctioneer();
        Setup a1 = eligible(a);
        start(a.accessToken(), a1.auctionId()).then().statusCode(200);
        String empty = createAuction(a, 2, 2);

        Response refused = start(a.accessToken(), empty);
        assertProblem(refused, 409, "OWNER_HAS_LIVE_AUCTION");
        assertThat((String) refused.path("liveAuctionId")).isEqualTo(a1.auctionId());
        assertThat((Object) refused.path("violations")).isNull();
        assertStillDraft(empty, 0);
    }

    @Test
    @Tag("AC-20")
    @Tag("BR-10")
    void notAuctionOwnerComesBeforeOwnerHasLiveAuction() {
        TestUser a = freshAuctioneer();
        Setup a1 = eligible(a);
        start(a.accessToken(), a1.auctionId()).then().statusCode(200);
        Setup a2 = eligible(a);
        TestUser b = freshAuctioneer();

        assertProblem(start(b.accessToken(), a2.auctionId()), 403, "NOT_AUCTION_OWNER");
    }

    @Test
    @Tag("AC-27")
    void liveAuctionIsListedFirstAndTheStatusFilterSplitsThem() {
        TestUser a = freshAuctioneer();
        Setup l1 = eligible(a, 3);
        String d1 = createAuction(a, 2, 2, 2);
        String d2 = createAuction(a, 2, 2, 1);
        start(a.accessToken(), l1.auctionId()).then().statusCode(200);
        String startedAt = view(a.accessToken(), l1.auctionId()).path("timing.startedAt");

        Response all = list(a.accessToken());
        all.then().statusCode(200);
        assertThat(itemIds(all)).containsExactly(l1.auctionId(), d2, d1);
        Map<String, Object> l1Item = findItem(all, l1.auctionId());
        assertThat(l1Item.get("status")).isEqualTo("LIVE");
        assertThat(l1Item.get("startedAt")).isEqualTo(startedAt);
        assertThat(l1Item).containsEntry("completedAt", null).doesNotContainKey("actionItems");

        Response live = list(a.accessToken(), Map.of("status", "LIVE"));
        live.then().statusCode(200);
        assertThat(itemIds(live)).containsExactly(l1.auctionId());
        Response draft = list(a.accessToken(), Map.of("status", "DRAFT"));
        draft.then().statusCode(200);
        assertThat(itemIds(draft)).containsExactly(d2, d1);
    }
}
