package com.cricketauction.functional;

import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertNotListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertPlayerOnlyItem;
import static com.cricketauction.functional.PlayerLinkTestHelper.draftAuctionId;
import static com.cricketauction.functional.PlayerLinkTestHelper.firstFive;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerLinkTestHelper.listedIds;
import static com.cricketauction.functional.PlayerLinkTestHelper.player;
import static com.cricketauction.functional.PlayerLinkTestHelper.zeroLed;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.registerUserWithLeadingDigit;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-021 AC-1, AC-3, AC-8, AC-9 (BR-1, BR-5, BR-7): a player added with a registered user's number links that
 * user, so the auction appears in their list as PLAYER; numbers that are not 10-digit Indian mobiles never link;
 * responses never show the link; the same number links in every auction it is added to.
 */
@Tag("FEAT-021")
class FEAT021LinkOnSaveFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void playerAddedWithRegisteredNumberIsListedForThatUser() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);
        assertNotListed(p, a1);

        Response added = postPlayer(a.accessToken(), a1, player("Virat", p.phone()));
        added.then().statusCode(201);

        Map<String, Object> item = itemFor(p, a1);
        assertPlayerOnlyItem(item);
        assertThat(item.get("status")).isEqualTo("DRAFT");
        assertThat(item.get("name")).isNotNull();
        assertThat(item).containsEntry("startedAt", null).containsEntry("completedAt", null);
        assertThat(item.get("scheduledStartAt")).isNotNull();
    }

    @Test
    @Tag("AC-1")
    void linkingDoesNotChangeTheAuctioneersItem() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        addPlayer(a, a1, "Virat", p.phone());

        Map<String, Object> auctioneerItem = itemFor(a, a1);
        assertThat(auctioneerItem.get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertThat(auctioneerItem.get("canManage")).isEqualTo(true);
    }

    @Test
    @Tag("AC-1")
    void otherRegisteredUsersDoNotSeeTheAuction() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        TestUser other = registerUserAccount("Kiran", "Das");
        String a1 = draftAuctionId(a, 48);

        addPlayer(a, a1, "Virat", p.phone());

        assertListed(p, a1);
        assertNotListed(other, a1);
    }

    @Test
    @Tag("BR-1")
    void numberStartingWithSixLinks() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p6 = registerUserWithLeadingDigit("Six", "Start", '6');
        String a1 = draftAuctionId(a, 48);

        addPlayer(a, a1, "Six", p6.phone());

        assertPlayerOnlyItem(itemFor(p6, a1));
    }

    @Test
    @Tag("BR-1")
    void numberStartingWithNineLinks() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p9 = registerUserWithLeadingDigit("Nine", "Start", '9');
        String a1 = draftAuctionId(a, 48);

        addPlayer(a, a1, "Nine", p9.phone());

        assertPlayerOnlyItem(itemFor(p9, a1));
    }

    @Test
    @Tag("BR-1")
    void onlyTheUserWhoseNumberWasAddedIsLinked() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        TestUser q = registerUserAccount("Rohit", "Sharma");
        String a1 = draftAuctionId(a, 48);

        addPlayer(a, a1, "Virat", p.phone());
        addPlayer(a, a1, "Nobody", null);

        assertListed(p, a1);
        assertNotListed(q, a1);
    }

    // ------------------------------------------------------------------ AC-3

    @Test
    @Tag("AC-3")
    void storyNumbersThatDoNotMatchAreAcceptedAndLinkNobody() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        postPlayer(a.accessToken(), a1, player("Short", "98765")).then().statusCode(201);
        postPlayer(a.accessToken(), a1, player("Zero", "0876500011")).then().statusCode(201);
        postPlayer(a.accessToken(), a1, player("NoPhone", null)).then().statusCode(201);

        assertNotListed(p, a1);
        assertThat(itemFor(a, a1).get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
    }

    @Test
    @Tag("AC-3")
    void firstFiveDigitsOfARegisteredNumberDoNotLink() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        postPlayer(a.accessToken(), a1, player("Short", firstFive(p))).then().statusCode(201);

        assertNotListed(p, a1);
        assertThat(listedIds(p, Map.of("role", "PLAYER"))).doesNotContain(a1);
    }

    @Test
    @Tag("AC-3")
    void registeredNumberWithLeadingZeroDoesNotLink() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        postPlayer(a.accessToken(), a1, player("Zero", zeroLed(p))).then().statusCode(201);

        assertNotListed(p, a1);
    }

    @Test
    @Tag("AC-3")
    void nineDigitsOfARegisteredNumberDoNotLink() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        postPlayer(a.accessToken(), a1, player("Nine", p.phone().substring(0, 9))).then().statusCode(201);
        postPlayer(a.accessToken(), a1, player("Tail", p.phone().substring(1))).then().statusCode(201);

        assertNotListed(p, a1);
    }

    @Test
    @Tag("AC-3")
    void emptyAndNullPhonesAreAcceptedAndLinkNobody() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        Map<String, Object> empty = player("Empty", null);
        empty.put("phone", "");
        Map<String, Object> explicitNull = player("Null", null);
        explicitNull.put("phone", null);
        postPlayer(a.accessToken(), a1, empty).then().statusCode(201);
        postPlayer(a.accessToken(), a1, explicitNull).then().statusCode(201);

        assertNotListed(p, a1);
        assertThat(itemFor(a, a1).get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
    }

    // ------------------------------------------------------------------ AC-8

    @Test
    @Tag("AC-8")
    void linkedPlayerHasTheSameKeysAsAnUnlinkedPlayer() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);
        String unregistered = FunctionalTestSupport.freshPhone();

        Response linked = postPlayer(a.accessToken(), a1, player("Virat", p.phone()));
        linked.then().statusCode(201);
        Response unlinked = postPlayer(a.accessToken(), a1, player("Rahul", unregistered));
        unlinked.then().statusCode(201);
        assertListed(p, a1);

        Map<String, Object> linkedCreated = linked.path("$");
        Map<String, Object> unlinkedCreated = unlinked.path("$");
        assertThat(linkedCreated.keySet()).isEqualTo(unlinkedCreated.keySet());
        assertNoLinkKeys(linkedCreated);

        Object linkedId = linked.path("id");
        Object unlinkedId = unlinked.path("id");
        Map<String, Object> linkedGet = getPlayer(a.accessToken(), a1, linkedId).then().statusCode(200).extract().path("$");
        Map<String, Object> unlinkedGet =
                getPlayer(a.accessToken(), a1, unlinkedId).then().statusCode(200).extract().path("$");
        assertThat(linkedGet.keySet()).isEqualTo(unlinkedGet.keySet());
        assertNoLinkKeys(linkedGet);
        assertThat(linkedGet.get("phone")).isEqualTo(p.phone());
    }

    @Test
    @Tag("AC-8")
    void linkedPlayerInListsAndPublicViewsShowsNoLink() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);

        long virat = addPlayer(a, a1, "Virat", p.phone());
        long rahul = addPlayer(a, a1, "Rahul", FunctionalTestSupport.freshPhone());

        List<Map<String, Object>> ownerList = listPlayers(a.accessToken(), a1).then().statusCode(200).extract().path("$");
        List<Map<String, Object>> publicList = listPlayers(a1).then().statusCode(200).extract().path("$");
        assertSameKeysAndNoLink(ownerList, virat, rahul);
        assertSameKeysAndNoLink(publicList, virat, rahul);

        Map<String, Object> publicGet = getPlayer(a1, virat).then().statusCode(200).extract().path("$");
        assertNoLinkKeys(publicGet);
        assertThat(publicGet).doesNotContainKey("phone");
    }

    private static void assertSameKeysAndNoLink(List<Map<String, Object>> players, long linkedId, long unlinkedId) {
        Map<String, Object> linked = byId(players, linkedId);
        Map<String, Object> unlinked = byId(players, unlinkedId);
        assertThat(linked.keySet()).isEqualTo(unlinked.keySet());
        assertNoLinkKeys(linked);
    }

    private static Map<String, Object> byId(List<Map<String, Object>> players, long id) {
        return players.stream()
                .filter(m -> ((Number) m.get("id")).longValue() == id)
                .findFirst()
                .orElseThrow();
    }

    private static void assertNoLinkKeys(Map<String, Object> playerObject) {
        assertThat(playerObject)
                .doesNotContainKey("userId")
                .doesNotContainKey("linked")
                .doesNotContainKey("user_id")
                .doesNotContainKey("user");
    }

    // ------------------------------------------------------------------ AC-9

    @Test
    @Tag("AC-9")
    void sameNumberInAnotherAuctionLinksThereToo() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Murthy");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);
        String b1 = draftAuctionId(b, 72);

        addPlayer(a, a1, "Virat", p.phone());
        addPlayer(b, b1, "Virat K", p.phone());

        assertThat(listedIds(p)).containsExactly(a1, b1);
        assertPlayerOnlyItem(itemFor(p, a1));
        assertPlayerOnlyItem(itemFor(p, b1));
        assertThat(itemFor(b, b1).get("myRoles")).isEqualTo(List.of("AUCTIONEER"));
        assertNotListed(a, b1);
        assertNotListed(b, a1);
    }
}
