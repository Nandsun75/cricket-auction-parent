package com.cricketauction.functional;

import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertNotListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertPlayerOnlyItem;
import static com.cricketauction.functional.PlayerLinkTestHelper.draftAuctionId;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerLinkTestHelper.listedIds;
import static com.cricketauction.functional.PlayerLinkTestHelper.player;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccountWithPhone;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-021 AC-2 (BR-3, E1-Q95): a player added with a number nobody has registered links nobody; when that number
 * registers, the new user's list includes the auction straight away, with the access token that
 * {@code /register/verify} returned. Only players that still carry the number at registration are linked.
 * LIVE and COMPLETED auctions are verified in FEAT-008 / FEAT-010 (notes left on those stories).
 * Own Spring context with a short OTP resend wait (200 ms), so the same number can open a second session.
 */
@Tag("FEAT-021")
class FEAT021LaterRegistrationFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortResend(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    void unregisteredNumberLinksWhenItRegisters() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);

        postPlayer(a.accessToken(), a1, player("Rahul", u)).then().statusCode(201);
        // nobody is linked: the only registered users around see a1 only through their own roles
        assertNotListed(p, a1);
        assertThat(itemFor(a, a1).get("myRoles")).isEqualTo(List.of("AUCTIONEER"));

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        Map<String, Object> item = itemFor(registered, a1);
        assertPlayerOnlyItem(item);
        assertThat(item.get("status")).isEqualTo("DRAFT");
    }

    @Test
    @Tag("AC-2")
    void verifyResponseCarriesTokensThatSeeTheAuctionImmediately() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        addPlayer(a, a1, "Rahul", u);

        Response verified = registerUser("Rahul", "Dravid", u);
        verified.then().statusCode(201);
        String accessToken = verified.path("accessToken");
        assertThat(accessToken).isNotBlank();
        assertThat((String) verified.path("refreshToken")).isNotBlank();

        TestUser registered = new TestUser(u, accessToken, "Rahul Dravid", null);
        assertThat(listedIds(registered)).containsExactly(a1);
        assertThat(listedIds(registered, Map.of("role", "PLAYER"))).containsExactly(a1);
    }

    @Test
    @Tag("AC-2")
    void registrationLinksThePlayerInEveryDraftAuctionWithThatNumber() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Murthy");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        String b1 = draftAuctionId(b, 72);
        addPlayer(a, a1, "Rahul", u);
        addPlayer(b, b1, "Rahul D", u);

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertThat(listedIds(registered)).containsExactly(a1, b1);
        assertPlayerOnlyItem(itemFor(registered, a1));
        assertPlayerOnlyItem(itemFor(registered, b1));
    }

    @Test
    @Tag("AC-2")
    void playerAddedWhileRegistrationAwaitsItsCodeLinksOnVerify() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);

        String challengeId = requestCode("Rahul", "Dravid", u);
        addPlayer(a, a1, "Rahul", u);
        Response verified = verify(challengeId, latestCode(u));
        verified.then().statusCode(201);

        TestUser registered = new TestUser(u, verified.path("accessToken"), "Rahul Dravid", null);
        assertPlayerOnlyItem(itemFor(registered, a1));
    }

    @Test
    @Tag("AC-2")
    void registeringWithoutAnyPlayerRowGivesAnEmptyList() {
        String u = FunctionalTestSupport.freshPhone();

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertThat(listedIds(registered)).isEmpty();
        assertThat(listedIds(registered, Map.of("role", "PLAYER"))).isEmpty();
    }

    // ------------------------------------------------------------------ BR-3: only rows that still carry the number

    @Test
    @Tag("BR-3")
    void playerDeletedBeforeRegistrationIsNotLinked() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        long rahul = addPlayer(a, a1, "Rahul", u);
        deletePlayer(a.accessToken(), a1, rahul).then().statusCode(204);

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertThat(listedIds(registered)).doesNotContain(a1);
    }

    @Test
    @Tag("BR-3")
    void playerWhosePhoneWasChangedBeforeRegistrationIsNotLinked() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        long rahul = addPlayer(a, a1, "Rahul", u);
        Map<String, Object> edit = editPlayerBody(player("Rahul", FunctionalTestSupport.freshPhone()), 0);
        putPlayer(a.accessToken(), a1, rahul, edit).then().statusCode(200);

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertThat(listedIds(registered)).doesNotContain(a1);
    }

    @Test
    @Tag("BR-3")
    void playerWhosePhoneWasClearedBeforeRegistrationIsNotLinked() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        long rahul = addPlayer(a, a1, "Rahul", u);
        putPlayer(a.accessToken(), a1, rahul, editPlayerBody(player("Rahul", null), 0)).then().statusCode(200);

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertThat(listedIds(registered)).doesNotContain(a1);
    }

    @Test
    @Tag("BR-3")
    void playerEditedToTheNumberBeforeRegistrationIsLinked() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        long rahul = addPlayer(a, a1, "Rahul", null);
        putPlayer(a.accessToken(), a1, rahul, editPlayerBody(player("Rahul", u), 0)).then().statusCode(200);

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertPlayerOnlyItem(itemFor(registered, a1));
    }

    @Test
    @Tag("BR-3")
    void auctionDeletedBeforeRegistrationIsNotListed() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        addPlayer(a, a1, "Rahul", u);
        AuctionTestHelper.deleteAuction(a.accessToken(), a1).then().statusCode(204);

        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);

        assertThat(listedIds(registered)).isEmpty();
    }

    @Test
    @Tag("BR-3")
    void secondSessionOfTheSameUserKeepsTheLink() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String u = FunctionalTestSupport.freshPhone();
        String a1 = draftAuctionId(a, 48);
        addPlayer(a, a1, "Rahul", u);
        TestUser registered = registerUserAccountWithPhone("Rahul", "Dravid", u);
        assertPlayerOnlyItem(itemFor(registered, a1));

        sleepMillis(400);
        Response again = secondSession(u);
        again.then().statusCode(200);
        TestUser secondToken = new TestUser(u, again.path("accessToken"), "Rahul Dravid", null);

        assertPlayerOnlyItem(itemFor(secondToken, a1));
    }
}
