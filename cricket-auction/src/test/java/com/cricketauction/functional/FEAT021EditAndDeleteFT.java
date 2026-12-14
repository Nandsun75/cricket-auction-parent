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
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-021 AC-4 (BR-2, BR-7): an edit that changes the phone re-links to the new number's user or unlinks; an edit
 * that keeps the phone keeps the link; deleting the player (or the auction) takes the auction out of the list.
 */
@Tag("FEAT-021")
class FEAT021EditAndDeleteFT extends FunctionalTestBase {

    private record Fixture(TestUser a, TestUser p, String a1, long virat) {}

    private static Fixture linkedVirat() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);
        long virat = addPlayer(a, a1, "Virat", p.phone());
        assertPlayerOnlyItem(itemFor(p, a1));
        return new Fixture(a, p, a1, virat);
    }

    private static Response edit(Fixture f, String phone, int version) {
        return putPlayer(f.a().accessToken(), f.a1(), f.virat(), editPlayerBody(player("Virat", phone), version));
    }

    // ------------------------------------------------------------------ AC-4 (the story's sequence)

    @Test
    @Tag("AC-4")
    void editingThePhoneUnlinksRelinksAndDeleteUnlinks() {
        Fixture f = linkedVirat();
        String u = FunctionalTestSupport.freshPhone();

        edit(f, u, 0).then().statusCode(200).body("version", equalTo(1));
        assertNotListed(f.p(), f.a1());

        edit(f, f.p().phone(), 1).then().statusCode(200);
        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));

        edit(f, null, 2).then().statusCode(200);
        assertNotListed(f.p(), f.a1());

        edit(f, f.p().phone(), 3).then().statusCode(200);
        assertListed(f.p(), f.a1());
        deletePlayer(f.a().accessToken(), f.a1(), f.virat()).then().statusCode(204);
        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("AC-4")
    void editToAnUnregisteredNumberUnlinks() {
        Fixture f = linkedVirat();

        edit(f, FunctionalTestSupport.freshPhone(), 0).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
        assertThat(listedIds(f.p(), Map.of("role", "PLAYER"))).doesNotContain(f.a1());
    }

    @Test
    @Tag("AC-4")
    void editBackToTheRegisteredNumberRelinks() {
        Fixture f = linkedVirat();
        edit(f, FunctionalTestSupport.freshPhone(), 0).then().statusCode(200);
        assertNotListed(f.p(), f.a1());

        edit(f, f.p().phone(), 1).then().statusCode(200);

        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));
    }

    @Test
    @Tag("AC-4")
    void removingThePhoneByOmittingItUnlinks() {
        Fixture f = linkedVirat();

        edit(f, null, 0).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("AC-4")
    void removingThePhoneWithNullUnlinks() {
        Fixture f = linkedVirat();
        Map<String, Object> body = editPlayerBody(player("Virat", null), 0);
        body.put("phone", null);

        putPlayer(f.a().accessToken(), f.a1(), f.virat(), body).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("AC-4")
    void removingThePhoneWithEmptyStringUnlinks() {
        Fixture f = linkedVirat();

        edit(f, "", 0).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("AC-4")
    void deletingTheLinkedPlayerUnlinks() {
        Fixture f = linkedVirat();

        deletePlayer(f.a().accessToken(), f.a1(), f.virat()).then().statusCode(204);

        assertNotListed(f.p(), f.a1());
        assertThat(listedIds(f.p(), Map.of("role", "PLAYER"))).isEmpty();
    }

    // ------------------------------------------------------------------ BR-2

    @Test
    @Tag("BR-2")
    void editToAnotherRegisteredNumberMovesTheLink() {
        Fixture f = linkedVirat();
        TestUser q = registerUserAccount("Rohit", "Sharma");

        edit(f, q.phone(), 0).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
        assertPlayerOnlyItem(itemFor(q, f.a1()));
    }

    @Test
    @Tag("BR-2")
    void editToANumberWithLeadingZeroUnlinks() {
        Fixture f = linkedVirat();

        edit(f, zeroLed(f.p()), 0).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("BR-2")
    void editToAShortNumberUnlinks() {
        Fixture f = linkedVirat();

        edit(f, firstFive(f.p()), 0).then().statusCode(200);

        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("BR-2")
    void editThatKeepsThePhoneKeepsTheLink() {
        Fixture f = linkedVirat();
        Map<String, Object> body = editPlayerBody(player("Virat", f.p().phone()), 0);
        body.put("firstName", "King");
        body.put("lastName", "Kohli");
        body.put("role", "ALL_ROUNDER");

        putPlayer(f.a().accessToken(), f.a1(), f.virat(), body)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("King"));

        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));
    }

    @Test
    @Tag("BR-2")
    void addingAPhoneByEditToAPlayerWithoutOneLinks() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String a1 = draftAuctionId(a, 48);
        long virat = addPlayer(a, a1, "Virat", null);
        assertNotListed(p, a1);

        putPlayer(a.accessToken(), a1, virat, editPlayerBody(player("Virat", p.phone()), 0))
                .then()
                .statusCode(200);

        assertPlayerOnlyItem(itemFor(p, a1));
    }

    @Test
    @Tag("BR-2")
    void editRefusedForAStaleVersionKeepsTheLink() {
        Fixture f = linkedVirat();
        edit(f, f.p().phone(), 0).then().statusCode(200);

        edit(f, FunctionalTestSupport.freshPhone(), 0)
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("CONCURRENT_UPDATE"));

        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));
    }

    @Test
    @Tag("BR-2")
    void editRefusedAsDuplicatePhoneLeavesBothLinksAsTheyWere() {
        Fixture f = linkedVirat();
        TestUser q = registerUserAccount("Rohit", "Sharma");
        long rohit = addPlayer(f.a(), f.a1(), "Rohit", q.phone());

        putPlayer(f.a().accessToken(), f.a1(), rohit, editPlayerBody(player("Rohit", f.p().phone()), 0))
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("PLAYER_ALREADY_IN_AUCTION"));

        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));
        assertPlayerOnlyItem(itemFor(q, f.a1()));
    }

    // ------------------------------------------------------------------ BR-7 / auction removal

    @Test
    @Tag("BR-7")
    void deletingTheAuctionTakesItOutOfThePlayersList() {
        Fixture f = linkedVirat();

        AuctionTestHelper.deleteAuction(f.a().accessToken(), f.a1()).then().statusCode(204);

        assertNotListed(f.p(), f.a1());
    }

    @Test
    @Tag("BR-7")
    void numberFreedByDeleteCanBeAddedAgainAndLinksAgain() {
        Fixture f = linkedVirat();
        deletePlayer(f.a().accessToken(), f.a1(), f.virat()).then().statusCode(204);
        assertNotListed(f.p(), f.a1());

        addPlayer(f.a(), f.a1(), "Virat again", f.p().phone());

        assertPlayerOnlyItem(itemFor(f.p(), f.a1()));
    }
}
