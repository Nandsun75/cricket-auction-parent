package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.SALE_PRICE;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.draftWithPhone;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.liveWithPhone;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.neverPutUpThenCompleted;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.saleSnapshot;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.soldThenCompleted;
import static com.cricketauction.functional.LinkAfterCompletionTestHelper.unsoldThenCompleted;
import static com.cricketauction.functional.OwnerInvitationTestHelper.get;
import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertNotListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertPlayerOnlyItem;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerLinkTestHelper.listedIds;
import static com.cricketauction.functional.RetentionTestHelper.assertRetainedPlayer;
import static com.cricketauction.functional.RetentionTestHelper.fixture;
import static com.cricketauction.functional.RetentionTestHelper.retain;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccountWithPhone;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LinkAfterCompletionTestHelper.PhoneAuction;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-032 AC-1..AC-3, BR-1, BR-2: a player added to an auction by phone number is linked to the user who registers
 * with that number later, whatever the auction's status, COMPLETED included, without changing any sale data and
 * without any acceptance step.
 * <p>
 * AC-1 names {@code GET /me/auctions}; the API contract is "No change", so the player view is the existing auction
 * list {@code GET /api/v1/auctions} (FEAT-002 BR-17 / FEAT-021): the item's {@code myRoles}, and the {@code role} and
 * {@code status} filters.
 */
@Tag("FEAT-032")
class FEAT032LinkAfterCompletionFT extends FunctionalTestBase {

    private static TestUser register(String phone) {
        return registerUserAccountWithPhone("Uday", "Kiran", phone);
    }

    private static void assertLinkedCompleted(TestUser u, String auctionId) {
        Map<String, Object> item = itemFor(u, auctionId);
        assertPlayerOnlyItem(item);
        assertThat(item.get("status")).isEqualTo("COMPLETED");
    }

    // ---------------------------------------------------------------- AC-1 COMPLETED auctions are linked

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("BR-2")
    void soldPlayerOfCompletedAuctionSeesItAfterRegistering() {
        String phone = freshPhone();
        PhoneAuction p = soldThenCompleted(phone);

        TestUser u = register(phone);

        assertThat(listedIds(u)).containsExactly(p.id());
        // BR-2: no acceptance: listed at once as a plain PLAYER, nothing pending, nothing to act on
        assertLinkedCompleted(u, p.id());
        assertThat((Boolean) get(u.accessToken(), p.id()).then().statusCode(200).extract().path("canManage"))
                .isFalse();
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void unsoldPlayerOfCompletedAuctionSeesItAfterRegistering() {
        String phone = freshPhone();
        PhoneAuction p = unsoldThenCompleted(phone);

        TestUser u = register(phone);

        assertThat(listedIds(u)).containsExactly(p.id());
        assertLinkedCompleted(u, p.id());
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void playerNeverPutUpInCompletedAuctionSeesItAfterRegistering() {
        String phone = freshPhone();
        PhoneAuction p = neverPutUpThenCompleted(phone);

        TestUser u = register(phone);

        assertThat(listedIds(u)).containsExactly(p.id());
        assertLinkedCompleted(u, p.id());
    }

    @Test
    @Tag("AC-1")
    void linkedCompletedAuctionMatchesPlayerRoleAndCompletedStatusFilters() {
        String phone = freshPhone();
        PhoneAuction p = soldThenCompleted(phone);

        TestUser u = register(phone);

        assertThat(listedIds(u, Map.of("role", "PLAYER"))).containsExactly(p.id());
        assertThat(listedIds(u, Map.of("status", "COMPLETED"))).containsExactly(p.id());
        assertThat(listedIds(u, Map.of("role", "PLAYER", "status", "COMPLETED"))).containsExactly(p.id());
        assertPlayerOnlyItem(itemFor(u, p.id(), Map.of("role", "PLAYER", "status", "COMPLETED")));
    }

    @Test
    @Tag("AC-1")
    void linkedCompletedAuctionIsNotUnderOtherRolesOrStatuses() {
        String phone = freshPhone();
        PhoneAuction p = soldThenCompleted(phone);

        TestUser u = register(phone);

        assertThat(listedIds(u, Map.of("role", "AUCTIONEER"))).isEmpty();
        assertThat(listedIds(u, Map.of("role", "TEAM_OWNER"))).isEmpty();
        assertThat(listedIds(u, Map.of("status", "DRAFT"))).isEmpty();
        assertThat(listedIds(u, Map.of("status", "LIVE"))).isEmpty();
        assertThat(listedIds(u, Map.of("role", "PLAYER", "status", "LIVE"))).isEmpty();
        assertThat(listedIds(u)).containsExactly(p.id());
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void completedAuctionsOfDifferentAuctioneersAreAllLinkedMostRecentFirst() {
        String phone = freshPhone();
        PhoneAuction first = soldThenCompleted(phone);
        PhoneAuction second = neverPutUpThenCompleted(phone);

        TestUser u = register(phone);

        // FEAT-002 BR-17 order: COMPLETED most recently completed first
        assertThat(listedIds(u)).containsExactly(second.id(), first.id());
        assertLinkedCompleted(u, first.id());
        assertLinkedCompleted(u, second.id());
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void onlyTheExactNumberIsLinkedInCompletedAuctions() {
        String phone = freshPhone();
        // FEAT-021 AC-3: the number must match exactly; FEAT-004 accepts these shapes as player phones
        PhoneAuction zeroLed = neverPutUpThenCompleted("0" + phone.substring(1));
        PhoneAuction firstFive = neverPutUpThenCompleted(phone.substring(0, 5));
        PhoneAuction exact = neverPutUpThenCompleted(phone);

        TestUser u = register(phone);

        assertThat(listedIds(u)).containsExactly(exact.id());
        assertNotListed(u, zeroLed.id());
        assertNotListed(u, firstFive.id());
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void someoneElseRegisteringIsNotLinkedToTheCompletedAuction() {
        String phone = freshPhone();
        PhoneAuction p = soldThenCompleted(phone);

        TestUser other = register(freshPhone());

        assertNotListed(other, p.id());
        assertThat(listedIds(other, Map.of("role", "PLAYER"))).isEmpty();
    }

    // ---------------------------------------------------------------- AC-2 DRAFT and LIVE linked as today

    @Test
    @Tag("AC-2")
    @Tag("BR-1")
    void draftLiveAndCompletedAuctionsAreAllLinkedInListOrder() {
        String phone = freshPhone();
        PhoneAuction completed = soldThenCompleted(phone);
        PhoneAuction draft = draftWithPhone(phone, 3);
        PhoneAuction live = liveWithPhone(phone, 2);

        TestUser u = register(phone);

        // FEAT-002 BR-17 order: LIVE, DRAFT, COMPLETED
        assertThat(listedIds(u)).containsExactly(live.id(), draft.id(), completed.id());
        for (PhoneAuction p : List.of(live, draft, completed)) {
            assertPlayerOnlyItem(itemFor(u, p.id()));
        }
        assertThat(listedIds(u, Map.of("role", "PLAYER")))
                .containsExactly(live.id(), draft.id(), completed.id());
        assertThat(listedIds(u, Map.of("status", "DRAFT"))).containsExactly(draft.id());
        assertThat(listedIds(u, Map.of("status", "LIVE"))).containsExactly(live.id());
        assertThat(listedIds(u, Map.of("status", "COMPLETED"))).containsExactly(completed.id());
    }

    @Test
    @Tag("AC-2")
    void draftAuctionAloneIsStillLinked() {
        String phone = freshPhone();
        PhoneAuction draft = draftWithPhone(phone, 1);

        TestUser u = register(phone);

        assertThat(listedIds(u)).containsExactly(draft.id());
        Map<String, Object> item = itemFor(u, draft.id());
        assertPlayerOnlyItem(item);
        assertThat(item.get("status")).isEqualTo("DRAFT");
    }

    @Test
    @Tag("AC-2")
    void liveAuctionAloneIsStillLinked() {
        String phone = freshPhone();
        PhoneAuction live = liveWithPhone(phone, 1);

        TestUser u = register(phone);

        assertThat(listedIds(u)).containsExactly(live.id());
        Map<String, Object> item = itemFor(u, live.id());
        assertPlayerOnlyItem(item);
        assertThat(item.get("status")).isEqualTo("LIVE");
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void auctionThatCompletesAfterRegistrationStaysLinked() {
        String phone = freshPhone();
        PhoneAuction p = liveWithPhone(phone, 1);
        TestUser u = register(phone);
        assertThat(listedIds(u)).containsExactly(p.id());

        complete(p.token(), p.id()).then().statusCode(200);

        assertThat(listedIds(u)).containsExactly(p.id());
        assertLinkedCompleted(u, p.id());
    }

    // ---------------------------------------------------------------- AC-3 sale data unchanged

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void soldTeamAndPriceAreUnchangedByLinking() {
        String phone = freshPhone();
        PhoneAuction p = soldThenCompleted(phone);
        List<Long> teams = List.of(p.team(0), p.team(1));
        Map<String, Object> before = saleSnapshot(p.token(), p.id(), p.playerId(), teams);
        @SuppressWarnings("unchecked")
        Map<String, Object> soldPlayer = (Map<String, Object>) before.get("player");
        assertThat(soldPlayer.get("status")).isEqualTo("SOLD");
        assertThat(((Number) soldPlayer.get("soldTeamId")).longValue()).isEqualTo(p.team(1));
        assertThat(((Number) soldPlayer.get("soldPrice")).longValue()).isEqualTo(SALE_PRICE);

        TestUser u = register(phone);
        assertListedOnce(u, p.id());

        assertThat(saleSnapshot(p.token(), p.id(), p.playerId(), teams)).isEqualTo(before);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void unsoldPlayerStaysUnsoldAfterLinking() {
        String phone = freshPhone();
        PhoneAuction p = unsoldThenCompleted(phone);
        List<Long> teams = List.of(p.team(0), p.team(1));
        Map<String, Object> before = saleSnapshot(p.token(), p.id(), p.playerId(), teams);
        @SuppressWarnings("unchecked")
        Map<String, Object> player = (Map<String, Object>) before.get("player");
        assertThat(player.get("status")).isEqualTo("UNSOLD");
        assertThat(player.get("soldTeamId")).isNull();
        assertThat(player.get("soldPrice")).isNull();

        TestUser u = register(phone);
        assertListedOnce(u, p.id());

        assertThat(saleSnapshot(p.token(), p.id(), p.playerId(), teams)).isEqualTo(before);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void retainedPlayerKeepsTeamAndRetainedPriceAfterLinking() {
        String phone = freshPhone();
        RetentionTestHelper.Fixture f = fixture(100_000L, 1_000L, 1, 3, 1, 2, 3, true);
        long playerId = addPlayer(f.a(), f.id(), "Uday", phone);
        assertRetainedPlayer(retain(f.token(), f.id(), f.team(0), playerId, 5_000L), 201, playerId, f.team(0), 5_000L);
        start(f.token(), f.id()).then().statusCode(200);
        complete(f.token(), f.id()).then().statusCode(200);
        List<Long> teams = List.of(f.team(0), f.team(1));
        Map<String, Object> before = saleSnapshot(f.token(), f.id(), playerId, teams);

        TestUser u = register(phone);
        assertListedOnce(u, f.id());

        assertThat(saleSnapshot(f.token(), f.id(), playerId, teams)).isEqualTo(before);
        assertRetainedPlayer(
                PlayerTestHelper.getPlayer(f.token(), f.id(), playerId).then().statusCode(200).extract().path("$"),
                playerId,
                f.team(0),
                5_000L);
    }

    private static void assertListedOnce(TestUser u, String auctionId) {
        assertThat(listedIds(u)).containsExactly(auctionId);
        assertLinkedCompleted(u, auctionId);
    }
}
