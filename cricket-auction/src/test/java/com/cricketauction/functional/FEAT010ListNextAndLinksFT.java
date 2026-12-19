package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.draftFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.itemIds;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.OwnerInvitationTestHelper.myTeam;
import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertPlayerOnlyItem;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerLinkTestHelper.listedIds;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.status;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccountWithPhone;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-010 AC-13, AC-14, AC-18, AC-19 (and BR-8, BR-9): auction list ordering and status filters across
 * LIVE / DRAFT / COMPLETED, releasing the owner's LIVE slot to start the next auction, team owner and
 * auctioneer lists after completion, and later registration linking LIVE and COMPLETED auctions (AC-19 as amended by FEAT-032).
 */
@Tag("FEAT-010")
class FEAT010ListNextAndLinksFT extends FunctionalTestBase {

    // ---------------------------------------------------------------- AC-13 List order and filters

    @Test
    @Tag("AC-13")
    @Tag("BR-8")
    void listOrdersLiveThenDraftByStartThenCompletedMostRecentFirstAndFiltersByStatus() {
        TestUser a = freshAuctioneer();

        // c1 completed first, c2 completed later
        Fixture c1 = completedFixture(a, 5);
        sleepMillis(50);
        Fixture c2 = completedFixture(a, 4);

        // l1 LIVE
        Fixture l1 = liveFixture(a, 3);

        // d1 (in 2 days) and d2 (in 1 day) DRAFT
        String d1 = createAuction(a, 2, 2, 2);
        String d2 = createAuction(a, 2, 2, 1);

        String c1StartedAt = view(a.accessToken(), c1.id()).path("timing.startedAt");
        String c1CompletedAt = view(a.accessToken(), c1.id()).path("timing.completedAt");
        String c2StartedAt = view(a.accessToken(), c2.id()).path("timing.startedAt");
        String c2CompletedAt = view(a.accessToken(), c2.id()).path("timing.completedAt");
        String l1StartedAt = view(a.accessToken(), l1.id()).path("timing.startedAt");

        Response all = list(a.accessToken());
        all.then().statusCode(200);
        assertThat(itemIds(all)).containsExactly(l1.id(), d2, d1, c2.id(), c1.id());

        Map<String, Object> c1Item = findItem(all, c1.id());
        assertThat(c1Item.get("status")).isEqualTo("COMPLETED");
        assertThat(c1Item.get("startedAt")).isEqualTo(c1StartedAt);
        assertThat(c1Item.get("completedAt")).isEqualTo(c1CompletedAt);
        assertThat(c1Item).doesNotContainKeys("actionItems", "startReadiness");

        Map<String, Object> c2Item = findItem(all, c2.id());
        assertThat(c2Item.get("status")).isEqualTo("COMPLETED");
        assertThat(c2Item.get("startedAt")).isEqualTo(c2StartedAt);
        assertThat(c2Item.get("completedAt")).isEqualTo(c2CompletedAt);
        assertThat(c2Item).doesNotContainKeys("actionItems", "startReadiness");

        Map<String, Object> l1Item = findItem(all, l1.id());
        assertThat(l1Item.get("status")).isEqualTo("LIVE");
        assertThat(l1Item.get("startedAt")).isEqualTo(l1StartedAt);
        assertThat(l1Item).containsEntry("completedAt", null).doesNotContainKey("actionItems");

        for (String draftId : List.of(d1, d2)) {
            Map<String, Object> draftItem = findItem(all, draftId);
            assertThat(draftItem.get("status")).isEqualTo("DRAFT");
            assertThat(draftItem).containsEntry("startedAt", null).containsEntry("completedAt", null);
        }

        // ?status=COMPLETED -> c2, c1
        assertThat(listedIds(a, Map.of("status", "COMPLETED"))).containsExactly(c2.id(), c1.id());

        // ?status=LIVE&status=COMPLETED -> l1, c2, c1
        assertThat(listedIds(a, Map.of("status", List.of("LIVE", "COMPLETED"))))
                .containsExactly(l1.id(), c2.id(), c1.id());

        // Sanity checks on single LIVE / DRAFT filters
        assertThat(listedIds(a, Map.of("status", "LIVE"))).containsExactly(l1.id());
        assertThat(listedIds(a, Map.of("status", "DRAFT"))).containsExactly(d2, d1);
    }

    // ---------------------------------------------------------------- AC-14 Next auction

    @Test
    @Tag("AC-14")
    @Tag("BR-9")
    void completingLiveAuctionFreesSlotSoOwnerCanStartNextAuction() {
        TestUser a = freshAuctioneer();
        Fixture a1 = liveFixture(a, 1);
        Fixture a2 = draftFixture(a, 2);
        long a2VersionBefore = a2.version();

        // While a1 is LIVE, starting a2 is refused with 409 OWNER_HAS_LIVE_AUCTION
        Response refused = start(a.accessToken(), a2.id());
        assertProblem(refused, 409, "OWNER_HAS_LIVE_AUCTION");
        assertThat((String) refused.path("liveAuctionId")).isEqualTo(a1.id());
        assertStillDraft(a2.id(), a2VersionBefore);

        // Complete a1, then start a2 -> both 200
        complete(a.accessToken(), a1.id()).then().statusCode(200);
        Response startedA2 = start(a.accessToken(), a2.id());
        startedA2.then().statusCode(200);
        assertThat((String) startedA2.path("status")).isEqualTo("LIVE");

        assertThat(status(a1.id())).isEqualTo("COMPLETED");
        assertThat(status(a2.id())).isEqualTo("LIVE");
    }

    // ---------------------------------------------------------------- AC-18 Lists of owners after completion

    @Test
    @Tag("AC-18")
    void teamOwnerAndAuctioneerListsReflectCompletedAuctionWithoutActionItems() {
        Fixture f = completedFixture();
        TestUser o1 = f.owner(0);
        long t1 = f.team(0);
        String t1Name = getTeam(f.token(), f.id(), t1).path("name");
        String completedAt = view(f.token(), f.id()).path("timing.completedAt");

        // O1's list includes the completed auction with TEAM_OWNER role and ACCEPTED myTeam
        Map<String, Object> o1Item = itemFor(o1, f.id());
        assertThat(o1Item.get("status")).isEqualTo("COMPLETED");
        assertThat(o1Item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER"));
        assertThat(o1Item.get("myTeam")).isEqualTo(myTeam(t1, t1Name, "ACCEPTED"));
        assertThat(o1Item.get("canManage")).isEqualTo(false);
        assertThat(o1Item.get("completedAt")).isEqualTo(completedAt);
        assertThat(o1Item).doesNotContainKeys("actionItems", "startReadiness");

        assertThat(listedIds(o1, Map.of("status", "COMPLETED"))).containsExactly(f.id());
        assertThat(listedIds(o1, Map.of("role", "TEAM_OWNER"))).containsExactly(f.id());

        // A's item has no actionItems
        Map<String, Object> aItem = itemFor(f.a(), f.id());
        assertThat(aItem.get("status")).isEqualTo("COMPLETED");
        assertThat(aItem.get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertThat(aItem.get("canManage")).isEqualTo(true);
        assertThat(aItem.get("completedAt")).isEqualTo(completedAt);
        assertThat(aItem).doesNotContainKeys("actionItems", "startReadiness");
    }

    // ---------------------------------------------------------------- AC-19 Later registration linking

    @Test
    @Tag("AC-19")
    @Tag("FEAT-032")
    void laterRegistrationLinksLiveAndCompletedAuctions() {
        // FEAT-032 BR-1 amends AC-19: a later registration links COMPLETED auctions too (previously not linked).
        TestUser a = freshAuctioneer();
        String uPhone = freshPhone();

        // a3: has a player with phone U, started and COMPLETED before a2 starts
        String a3 = createAuctionId(a.accessToken(), auctionBody(2, 2, 1));
        fill(a, a3, 2, 3);
        addPlayer(a, a3, "Uday", uPhone);
        start(a.accessToken(), a3).then().statusCode(200);
        complete(a.accessToken(), a3).then().statusCode(200);

        // a2: has a player with phone U, started and currently LIVE
        String a2 = createAuctionId(a.accessToken(), auctionBody(2, 2, 2));
        fill(a, a2, 2, 3);
        addPlayer(a, a2, "Uday", uPhone);
        start(a.accessToken(), a2).then().statusCode(200);

        // U now registers and logs in (register/verify returns 201 + accessToken)
        TestUser u = registerUserAccountWithPhone("Uday", "Kiran", uPhone);

        // U's list has LIVE a2 then COMPLETED a3, both with myRoles = ["PLAYER"]
        assertThat(listedIds(u)).containsExactly(a2, a3);
        Map<String, Object> a2Item = itemFor(u, a2);
        assertPlayerOnlyItem(a2Item);
        assertThat(a2Item.get("status")).isEqualTo("LIVE");
        Map<String, Object> a3Item = itemFor(u, a3);
        assertPlayerOnlyItem(a3Item);
        assertThat(a3Item.get("status")).isEqualTo("COMPLETED");

        assertThat(listedIds(u, Map.of("status", "COMPLETED"))).containsExactly(a3);
        assertThat(listedIds(u, Map.of("role", "PLAYER"))).containsExactly(a2, a3);
    }
}
