package com.cricketauction.functional;

import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertNotListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertPlayerOnlyItem;
import static com.cricketauction.functional.PlayerLinkTestHelper.draftAuctionId;
import static com.cricketauction.functional.PlayerLinkTestHelper.ids;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerLinkTestHelper.listAuctions;
import static com.cricketauction.functional.PlayerLinkTestHelper.listedIds;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-021 AC-5, AC-6 (BR-5, BR-7; FEAT-002 BR-17): the PLAYER role in the list, the role filter, combined roles in
 * one item (order AUCTIONEER, TEAM_OWNER, PLAYER), {@code myTeam} and {@code canManage}, and how removing one role
 * leaves the others.
 */
@Tag("FEAT-021")
class FEAT021RolesAndFilterFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-5

    private record RoleFixture(TestUser a, TestUser p, String a1, String p1) {}

    /** P is a linked player in A's a1 (scheduled later) and the auctioneer of p1 (scheduled earlier). */
    private static RoleFixture roleFixture() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 72);
        String p1 = draftAuctionId(p, 24);
        addPlayer(a, a1, "Virat", p.phone());
        return new RoleFixture(a, p, a1, p1);
    }

    @Test
    @Tag("AC-5")
    void roleFilterPlayerGivesOnlyTheLinkedAuction() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p(), Map.of("role", "PLAYER"))).containsExactly(f.a1());
    }

    @Test
    @Tag("AC-5")
    void roleFilterAuctioneerGivesOnlyTheOwnAuction() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p(), Map.of("role", "AUCTIONEER"))).containsExactly(f.p1());
    }

    @Test
    @Tag("AC-5")
    void noFilterGivesBothInScheduledOrder() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p())).containsExactly(f.p1(), f.a1());
        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));
        Map<String, Object> own = itemFor(f.p(), f.p1());
        assertThat(own.get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertThat(own.get("canManage")).isEqualTo(true);
    }

    @Test
    @Tag("AC-5")
    void noFilterOrderFollowsScheduledStartNotRole() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 24);
        String p1 = draftAuctionId(p, 72);
        addPlayer(a, a1, "Virat", p.phone());

        assertThat(listedIds(p)).containsExactly(a1, p1);
    }

    @Test
    @Tag("AC-5")
    void repeatedRoleFilterGivesBoth() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p(), Map.of("role", List.of("PLAYER", "AUCTIONEER")))).containsExactly(f.p1(), f.a1());
    }

    @Test
    @Tag("AC-5")
    void roleFilterTeamOwnerGivesNothingForAPlayer() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p(), Map.of("role", "TEAM_OWNER"))).isEmpty();
    }

    @Test
    @Tag("AC-5")
    void roleAndStatusCombineByAnd() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p(), Map.of("role", "PLAYER", "status", "DRAFT"))).containsExactly(f.a1());
        assertThat(listedIds(f.p(), Map.of("role", "PLAYER", "status", "LIVE"))).isEmpty();
        assertThat(listedIds(f.p(), Map.of("role", "PLAYER", "status", "COMPLETED"))).isEmpty();
    }

    @Test
    @Tag("AC-5")
    void pagingRunsAcrossRoles() {
        RoleFixture f = roleFixture();

        assertThat(listedIds(f.p(), Map.of("size", 1, "page", 0))).containsExactly(f.p1());
        assertThat(listedIds(f.p(), Map.of("size", 1, "page", 1))).containsExactly(f.a1());
        assertThat(listedIds(f.p(), Map.of("size", 1, "page", 2))).isEmpty();
        assertThat(listedIds(f.p(), Map.of("role", "PLAYER", "size", 1, "page", 1))).isEmpty();
    }

    @Test
    @Tag("EDGE")
    void lowerCaseRoleValueIsRejected() {
        RoleFixture f = roleFixture();

        listAuctions(f.p(), Map.of("role", "player"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("role"));
    }

    @Test
    @Tag("EDGE")
    void unknownRoleValueIsRejected() {
        RoleFixture f = roleFixture();

        listAuctions(f.p(), Map.of("role", "VIEWER"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("role"));
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void pendingTeamOwnerWhoIsAlsoAPlayerIsListedOnceWithBothRoles() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = draftAuctionId(a, 48);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());

        addPlayer(a, a1, "Ravi", o1.phone());

        Map<String, Object> item = itemFor(o1, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER", "PLAYER"));
        assertThat(item.get("canManage")).isEqualTo(false);
        assertMyTeam(item, t1, "Hyderabad Hawks", "PENDING");
        assertThat(item).doesNotContainKey("actionItems").doesNotContainKey("startReadiness");
        assertThat(listedIds(o1, Map.of("role", "PLAYER"))).containsExactly(a1);
        assertThat(listedIds(o1, Map.of("role", "TEAM_OWNER"))).containsExactly(a1);
        assertThat(listedIds(o1, Map.of("role", "AUCTIONEER"))).isEmpty();
    }

    @Test
    @Tag("AC-6")
    void playerFirstThenTeamOwnerGivesTheSameItem() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = draftAuctionId(a, 48);
        addPlayer(a, a1, "Ravi", o1.phone());
        assertPlayerOnlyItem(itemFor(o1, a1));

        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());

        Map<String, Object> item = itemFor(o1, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER", "PLAYER"));
        assertMyTeam(item, t1, "Hyderabad Hawks", "PENDING");
    }

    @Test
    @Tag("AC-6")
    void auctioneerAddedAsPlayerOfOwnAuctionHasBothRolesAndManages() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String a1 = draftAuctionId(a, 48);

        addPlayer(a, a1, "Asha", a.phone());

        Map<String, Object> item = itemFor(a, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("AUCTIONEER", "PLAYER"));
        assertThat(item.get("canManage")).isEqualTo(true);
        assertThat(item).containsEntry("myTeam", null);
        assertThat(listedIds(a, Map.of("role", "PLAYER"))).containsExactly(a1);
        assertThat(listedIds(a, Map.of("role", "AUCTIONEER"))).containsExactly(a1);
    }

    @Test
    @Tag("AC-6")
    void auctioneerWhoIsAlsoPlayerKeepsActionItemsOnTheDraftItem() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String a1 = draftAuctionId(a, 48);
        Map<String, Object> before = itemFor(a, a1);

        addPlayer(a, a1, "Asha", a.phone());

        Map<String, Object> after = itemFor(a, a1);
        assertThat(after.containsKey("actionItems")).isEqualTo(before.containsKey("actionItems"));
    }

    @Test
    @Tag("AC-6")
    void auctioneerAddedAsPlayerInAnotherAuctionHasOnlyThePlayerRoleThere() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Murthy");
        String a1 = draftAuctionId(a, 24);
        String b1 = draftAuctionId(b, 48);

        addPlayer(b, b1, "Asha", a.phone());

        assertThat(itemFor(a, a1).get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertPlayerOnlyItem(itemFor(a, b1));
        assertThat(listedIds(a)).containsExactly(a1, b1);
    }

    // ------------------------------------------------------------------ BR-5 with FEAT-017 owner states

    @Test
    @Tag("BR-5")
    void acceptedTeamOwnerWhoIsAlsoAPlayer() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = draftAuctionId(a, 48);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        accept(o1.accessToken(), a1, t1).then().statusCode(200);

        addPlayer(a, a1, "Ravi", o1.phone());

        Map<String, Object> item = itemFor(o1, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER", "PLAYER"));
        assertMyTeam(item, t1, "Hyderabad Hawks", "ACCEPTED");
    }

    @Test
    @Tag("BR-5")
    void rejectedTeamOwnerWhoIsAlsoAPlayer() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = draftAuctionId(a, 48);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        reject(o1.accessToken(), a1, t1).then().statusCode(200);

        addPlayer(a, a1, "Ravi", o1.phone());

        Map<String, Object> item = itemFor(o1, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER", "PLAYER"));
        assertMyTeam(item, t1, "Hyderabad Hawks", "REJECTED");
        assertThat(item.get("canManage")).isEqualTo(false);
    }

    // ------------------------------------------------------------------ BR-7 with other roles

    @Test
    @Tag("BR-7")
    void deletingThePlayerLeavesTheTeamOwnerRole() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = draftAuctionId(a, 48);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        long ravi = addPlayer(a, a1, "Ravi", o1.phone());

        deletePlayer(a.accessToken(), a1, ravi).then().statusCode(204);

        Map<String, Object> item = itemFor(o1, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER"));
        assertMyTeam(item, t1, "Hyderabad Hawks", "PENDING");
        assertThat(listedIds(o1, Map.of("role", "PLAYER"))).isEmpty();
    }

    @Test
    @Tag("BR-7")
    void deletingTheTeamLeavesThePlayerRole() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = draftAuctionId(a, 48);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        addPlayer(a, a1, "Ravi", o1.phone());

        deleteTeam(a.accessToken(), a1, t1).then().statusCode(204);

        assertPlayerOnlyItem(itemFor(o1, a1));
    }

    @Test
    @Tag("BR-7")
    void auctioneerPlayerRowDeletedLeavesTheAuctioneerRole() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String a1 = draftAuctionId(a, 48);
        long asha = addPlayer(a, a1, "Asha", a.phone());

        deletePlayer(a.accessToken(), a1, asha).then().statusCode(204);

        Map<String, Object> item = itemFor(a, a1);
        assertThat(item.get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertThat(listedIds(a, Map.of("role", "PLAYER"))).isEmpty();
    }

    @Test
    @Tag("BR-7")
    void deletedPlayerOnlyUserLosesTheAuctionCompletely() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);
        long virat = addPlayer(a, a1, "Virat", p.phone());

        deletePlayer(a.accessToken(), a1, virat).then().statusCode(204);

        assertNotListed(p, a1);
        assertThat(ids(listAuctions(p))).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static void assertMyTeam(Map<String, Object> item, long teamId, String name, String ownerStatus) {
        Map<String, Object> myTeam = (Map<String, Object>) item.get("myTeam");
        assertThat(myTeam).as("myTeam").isNotNull();
        assertThat(((Number) myTeam.get("id")).longValue()).isEqualTo(teamId);
        assertThat(myTeam.get("name")).isEqualTo(name);
        assertThat(myTeam.get("ownerStatus")).isEqualTo(ownerStatus);
    }
}
