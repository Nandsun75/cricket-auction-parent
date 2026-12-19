package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.GuestTestHelper.me;
import static com.cricketauction.functional.GuestUpgradeTestHelper.RESEND_PAUSE_MS;
import static com.cricketauction.functional.GuestUpgradeTestHelper.awaitManages;
import static com.cricketauction.functional.GuestUpgradeTestHelper.canManage;
import static com.cricketauction.functional.GuestUpgradeTestHelper.freshGuestSession;
import static com.cricketauction.functional.GuestUpgradeTestHelper.listedIds;
import static com.cricketauction.functional.GuestUpgradeTestHelper.loginWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.registerBody;
import static com.cricketauction.functional.GuestUpgradeTestHelper.registerWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendLogin;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendLoginVerify;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendRegister;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendRegisterVerify;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sub;
import static com.cricketauction.functional.GuestUpgradeTestHelper.waitOutMoveWindow;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.GuestUpgradeTestHelper.Guest;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-030 BR-1 and AC-5, answers agreed with the user on 2026-12-19:
 * <ul>
 *   <li>question 1: the token on the first call (/register or /login) decides; a token sent only on /verify, or a
 *       different guest's token on /verify, is ignored;</li>
 *   <li>question 6: a registered user's own (non-guest) token sent with register or login is ignored like an invalid
 *       guest token, so nothing moves.</li>
 * </ul>
 */
@Tag("FEAT-030")
class FEAT030TokenPlacementFT extends GuestUpgradeTestBase {

    private static String registerChallenge(String bearer, String phone) {
        return sendRegister(bearer, registerBody("Asha", "Rao", phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
    }

    private static String loginChallenge(String bearer, String phone) {
        sleepMillis(RESEND_PAUSE_MS);
        return sendLogin(bearer, phone).then().statusCode(202).extract().path("challengeId");
    }

    // ------------------------------------------------------------------ question 1 on register

    @Test
    @Tag("BR-1")
    @Tag("AC-1")
    void aGuestTokenOnlyOnRegisterIsEnoughToUpgrade() {
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String phone = freshPhone();
        String challenge = registerChallenge(guest.accessToken(), phone);

        Response verified = sendRegisterVerify(null, challenge, latestCode(phone));

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(guest.userId());
        assertThat(canManage(access, auctionId)).isTrue();
    }

    @Test
    @Tag("BR-1")
    @Tag("AC-5")
    void aGuestTokenOnlyOnRegisterVerifyIsIgnored() {
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String phone = freshPhone();
        String challenge = registerChallenge(null, phone);

        Response verified = sendRegisterVerify(guest.accessToken(), challenge, latestCode(phone));

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isNotEqualTo(guest.userId());
        assertThat(listedIds(access)).isEmpty();
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(guest.accessToken(), auctionId)).isTrue();
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void aDifferentGuestOnRegisterVerifyIsIgnoredAndTheFirstGuestIsUpgraded() {
        Guest first = freshGuestSession();
        String firstAuction = createAuctionId(first.accessToken(), validCreateBody());
        Guest second = freshGuestSession();
        String secondAuction = createAuctionId(second.accessToken(), validCreateBody());
        String phone = freshPhone();
        String challenge = registerChallenge(first.accessToken(), phone);

        Response verified = sendRegisterVerify(second.accessToken(), challenge, latestCode(phone));

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(first.userId());
        assertThat(listedIds(access)).containsExactly(firstAuction);
        me(second.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(second.accessToken(), secondAuction)).isTrue();
    }

    // ------------------------------------------------------------------ question 1 on login

    @Test
    @Tag("BR-1")
    @Tag("AC-2")
    void aGuestTokenOnlyOnLoginIsEnoughToMerge() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String challenge = loginChallenge(guest.accessToken(), account.phone());

        Response verified = sendLoginVerify(null, challenge, latestCode(account.phone()));

        verified.then().statusCode(200);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(sub(account.accessToken()));
        awaitManages(access, auctionId);
        assertProblem(me(guest.accessToken()), 401, "UNAUTHENTICATED");
    }

    @Test
    @Tag("BR-1")
    @Tag("AC-5")
    void aGuestTokenOnlyOnLoginVerifyIsIgnored() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String challenge = loginChallenge(null, account.phone());

        Response verified = sendLoginVerify(guest.accessToken(), challenge, latestCode(account.phone()));

        verified.then().statusCode(200);
        String access = verified.path("accessToken");
        waitOutMoveWindow();
        assertThat(listedIds(access)).doesNotContain(auctionId);
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(guest.accessToken(), auctionId)).isTrue();
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void aDifferentGuestOnLoginVerifyIsIgnoredAndTheFirstGuestIsMerged() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest first = freshGuestSession();
        String firstAuction = createAuctionId(first.accessToken(), validCreateBody());
        Guest second = freshGuestSession();
        String secondAuction = createAuctionId(second.accessToken(), validCreateBody());
        String challenge = loginChallenge(first.accessToken(), account.phone());

        Response verified = sendLoginVerify(second.accessToken(), challenge, latestCode(account.phone()));

        verified.then().statusCode(200);
        String access = verified.path("accessToken");
        awaitManages(access, firstAuction);
        assertThat(listedIds(access)).containsExactly(firstAuction);
        me(second.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(second.accessToken(), secondAuction)).isTrue();
    }

    // ------------------------------------------------------------------ question 6: a registered user's own token

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aRegisteredUsersTokenSentWithLoginToAnotherAccountMovesNothing() {
        TestUser owner = registerUserAccount("Kiran", "Das");
        String ownersAuction = createAuctionId(owner.accessToken(), validCreateBody());
        TestUser account = registerUserAccount("Asha", "Rao");

        Response login = loginWith(owner.accessToken(), account.phone());

        login.then().statusCode(200);
        assertThat(sub(login.path("accessToken"))).isEqualTo(sub(account.accessToken()));
        waitOutMoveWindow();
        assertThat(listedIds(login.path("accessToken"))).isEmpty();
        assertThat(canManage(owner.accessToken(), ownersAuction)).isTrue();
        me(owner.accessToken()).then().statusCode(200).body("guest", equalTo(false));
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aRegisteredUsersTokenSentWithRegisterCreatesANewUserAndLeavesTheOwnerAlone() {
        TestUser owner = registerUserAccount("Kiran", "Das");
        String ownersAuction = createAuctionId(owner.accessToken(), validCreateBody());

        Response verified = registerWith(owner.accessToken(), "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isNotEqualTo(sub(owner.accessToken()));
        assertThat(listedIds(access)).isEmpty();
        assertThat(canManage(owner.accessToken(), ownersAuction)).isTrue();
        // the owner's own number still logs in to the owner's account
        Response ownerLogin = loginWith(null, owner.phone());
        ownerLogin.then().statusCode(200).body("firstName", equalTo("Kiran"));
        assertThat(sub(ownerLogin.path("accessToken"))).isEqualTo(sub(owner.accessToken()));
    }
}
