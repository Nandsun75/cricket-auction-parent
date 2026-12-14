package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.itemIds;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-017 AC-6 to AC-10 (BR-8, BR-9): the auctions where the caller owns a team appear in their auction list with
 * {@code myRoles}, {@code myTeam} and {@code canManage = false}, declined ones stay listed, an owner change or team
 * removal takes the auction out of the old owner's list, mixed roles are ordered and filtered, and paging spans roles.
 * List items never carry {@code startReadiness} (BR-9, BA answer 2026-12-14).
 */
@Tag("FEAT-017")
class FEAT017OwnerListFT extends FunctionalTestBase {

    private record Fixture(TestUser a, TestUser o1, TestUser o2, TestUser o3, TestUser b, String a1, long t1, long t2) {}

    private static Fixture fixture() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", "Reddy");
        TestUser o3 = registerUserAccount("Kiran", "Das");
        TestUser b = registerUserAccount("Bala", "Murthy");
        String a1 = createAuction(a, 4, 5);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), a1, "Chennai Chargers", o2.phone());
        return new Fixture(a, o1, o2, o3, b, a1, t1, t2);
    }

    private static Map<String, Object> ownerItem(TestUser owner, String auctionId) {
        Response listed = list(owner.accessToken());
        listed.then().statusCode(200);
        Map<String, Object> item = findItem(listed, auctionId);
        assertThat(item).as("auction %s in the owner's list", auctionId).isNotNull();
        return item;
    }

    @SuppressWarnings("unchecked")
    private static void assertOwnerItem(Map<String, Object> item, long teamId, String teamName, String ownerStatus) {
        assertThat(item.get("status")).isEqualTo("DRAFT");
        assertThat(item.get("myRoles")).isEqualTo(List.of("TEAM_OWNER"));
        assertThat(item.get("canManage")).isEqualTo(false);
        assertThat(item).doesNotContainKey("actionItems").doesNotContainKey("startReadiness");
        Map<String, Object> myTeam = (Map<String, Object>) item.get("myTeam");
        assertThat(myTeam).isNotNull();
        assertThat(((Number) myTeam.get("id")).longValue()).isEqualTo(teamId);
        assertThat(myTeam.get("name")).isEqualTo(teamName);
        assertThat(myTeam.get("ownerStatus")).isEqualTo(ownerStatus);
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void pendingInvitationIsListedForTheOwnerOnly() {
        Fixture f = fixture();

        assertOwnerItem(ownerItem(f.o1(), f.a1()), f.t1(), "Hyderabad Hawks", "PENDING");
        accept(f.o1().accessToken(), f.a1(), f.t1()).then().statusCode(200);
        assertOwnerItem(ownerItem(f.o1(), f.a1()), f.t1(), "Hyderabad Hawks", "ACCEPTED");

        Response bList = list(f.b().accessToken());
        bList.then().statusCode(200);
        assertThat(itemIds(bList)).doesNotContain(f.a1());
        assertThat(((Number) bList.path("totalElements")).intValue()).isZero();
    }

    // ------------------------------------------------------------------ AC-7

    @Test
    @Tag("AC-7")
    void declinedInvitationStaysListedAsRejected() {
        Fixture f = fixture();
        reject(f.o2().accessToken(), f.a1(), f.t2()).then().statusCode(200);

        assertOwnerItem(ownerItem(f.o2(), f.a1()), f.t2(), "Chennai Chargers", "REJECTED");
        Response filtered = list(f.o2().accessToken(), Map.of("role", "TEAM_OWNER"));
        filtered.then().statusCode(200);
        assertThat(itemIds(filtered)).containsExactly(f.a1());
        assertOwnerItem(findItem(filtered, f.a1()), f.t2(), "Chennai Chargers", "REJECTED");

        accept(f.o2().accessToken(), f.a1(), f.t2()).then().statusCode(200);
        assertOwnerItem(ownerItem(f.o2(), f.a1()), f.t2(), "Chennai Chargers", "ACCEPTED");
    }

    // ------------------------------------------------------------------ AC-8

    @Test
    @Tag("AC-8")
    void ownerChangeAndTeamRemovalTakeTheAuctionOutOfTheOldOwnersList() {
        Fixture f = fixture();
        reject(f.o2().accessToken(), f.a1(), f.t2()).then().statusCode(200);

        putTeam(f.a().accessToken(), f.a1(), f.t2(), editTeamBody("Chennai Chargers", f.o3().phone(), 1))
                .then()
                .statusCode(200);
        Response o2List = list(f.o2().accessToken());
        o2List.then().statusCode(200);
        assertThat(itemIds(o2List)).doesNotContain(f.a1());
        assertOwnerItem(ownerItem(f.o3(), f.a1()), f.t2(), "Chennai Chargers", "PENDING");

        deleteTeam(f.a().accessToken(), f.a1(), f.t1()).then().statusCode(204);
        Response o1List = list(f.o1().accessToken());
        o1List.then().statusCode(200);
        assertThat(itemIds(o1List)).doesNotContain(f.a1());
        assertThat(((Number) o1List.path("totalElements")).intValue()).isZero();
    }

    @Test
    @Tag("EDGE")
    void deletedAuctionLeavesEveryOwnersList() {
        Fixture f = fixture();
        accept(f.o1().accessToken(), f.a1(), f.t1()).then().statusCode(200);
        deleteAuction(f.a().accessToken(), f.a1()).then().statusCode(204);
        for (TestUser owner : List.of(f.o1(), f.o2())) {
            Response listed = list(owner.accessToken());
            listed.then().statusCode(200);
            assertThat(itemIds(listed)).doesNotContain(f.a1());
        }
    }

    // ------------------------------------------------------------------ AC-9

    @Test
    @Tag("AC-9")
    void mixedRolesAreOrderedByStartAndFilteredByRole() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String a1 = createAuction(a, 4, 5, 1);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        String o1Own = createAuction(o1, 4, 5, 3);

        Response all = list(o1.accessToken());
        all.then().statusCode(200);
        assertThat(itemIds(all)).containsExactly(a1, o1Own);
        assertThat(((Number) all.path("totalElements")).intValue()).isEqualTo(2);
        assertOwnerItem(findItem(all, a1), t1, "Hyderabad Hawks", "PENDING");
        Map<String, Object> own = findItem(all, o1Own);
        assertThat(own.get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertThat(own).containsKey("myTeam");
        assertThat(own.get("myTeam")).isNull();
        assertThat(own.get("canManage")).isEqualTo(true);
        assertThat(own).doesNotContainKey("startReadiness");

        assertThat(itemIds(list(o1.accessToken(), Map.of("role", "TEAM_OWNER")))).containsExactly(a1);
        assertThat(itemIds(list(o1.accessToken(), Map.of("role", "AUCTIONEER")))).containsExactly(o1Own);
        Response player = list(o1.accessToken(), Map.of("role", "PLAYER"));
        player.then().statusCode(200);
        assertThat(itemIds(player)).isEmpty();
        assertThat(((Number) player.path("totalElements")).intValue()).isZero();
        assertThat(itemIds(list(o1.accessToken(), Map.of("status", "DRAFT", "role", "TEAM_OWNER")))).containsExactly(a1);
        assertThat(itemIds(list(o1.accessToken(), Map.of("status", "LIVE", "role", "TEAM_OWNER")))).isEmpty();
    }

    // ------------------------------------------------------------------ AC-10

    @Test
    @Tag("AC-10")
    void pagingSpansRolesInStartOrderWithEachAuctionOnce() {
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        List<String> expected = new ArrayList<>();
        // Days ahead 1..5, roles interleaved: owner, auctioneer, owner, auctioneer, owner
        for (int day = 1; day <= 5; day++) {
            if (day % 2 == 1) {
                TestUser auctioneer = registerUserAccount("Asha", "Rao");
                String id = createAuction(auctioneer, 4, 5, day);
                createTeamId(auctioneer.accessToken(), id, "Hyderabad Hawks", o1.phone());
                expected.add(id);
            } else {
                expected.add(createAuction(o1, 4, 5, day));
            }
        }

        List<String> seen = new ArrayList<>();
        int[] sizes = {2, 2, 1};
        for (int page = 0; page < 3; page++) {
            Response listed = list(o1.accessToken(), Map.of("size", 2, "page", page));
            listed.then().statusCode(200);
            assertThat(((Number) listed.path("page")).intValue()).isEqualTo(page);
            assertThat(((Number) listed.path("size")).intValue()).isEqualTo(2);
            assertThat(((Number) listed.path("totalElements")).intValue()).isEqualTo(5);
            List<String> ids = itemIds(listed);
            assertThat(ids).as("page %d", page).hasSize(sizes[page]);
            seen.addAll(ids);
        }
        assertThat(seen).containsExactlyElementsOf(expected);

        Response beyond = list(o1.accessToken(), Map.of("size", 2, "page", 3));
        beyond.then().statusCode(200);
        assertThat(itemIds(beyond)).isEmpty();
        assertThat(((Number) beyond.path("totalElements")).intValue()).isEqualTo(5);
    }
}
