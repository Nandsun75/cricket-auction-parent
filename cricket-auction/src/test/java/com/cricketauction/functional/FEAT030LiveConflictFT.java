package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.CompleteAuctionTestHelper.assertStillLive;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.GuestTestHelper.me;
import static com.cricketauction.functional.GuestUpgradeTestHelper.RESEND_PAUSE_MS;
import static com.cricketauction.functional.GuestUpgradeTestHelper.awaitManages;
import static com.cricketauction.functional.GuestUpgradeTestHelper.canManage;
import static com.cricketauction.functional.GuestUpgradeTestHelper.freshGuestSession;
import static com.cricketauction.functional.GuestUpgradeTestHelper.listedIds;
import static com.cricketauction.functional.GuestUpgradeTestHelper.loginWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendLogin;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendLoginVerify;
import static com.cricketauction.functional.GuestUpgradeTestHelper.waitOutMoveWindow;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.GuestUpgradeTestHelper.Guest;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-030 BR-4 and AC-3: when the guest and the existing account both have a LIVE auction, the login is refused
 * with 409 GUEST_MERGE_LIVE_CONFLICT and nothing changes. Agreed with the user (question 4, 2026-12-19): /login still
 * answers 202, the 409 comes at /login/verify, the code is used up, the guest stays signed in and the account's own
 * session is not signed out.
 */
@Tag("FEAT-030")
class FEAT030LiveConflictFT extends GuestUpgradeTestBase {

    private record Conflict(
            TestUser account, String accountRefresh, Guest guest, Fixture accountLive, Fixture guestLive) {}

    private static Conflict bothLive() {
        String phone = freshPhone();
        Response registration = registerUser("Asha", "Rao", phone);
        registration.then().statusCode(201);
        TestUser account = new TestUser(phone, registration.path("accessToken"), "Asha Rao", null);
        Fixture accountLive = liveFixture(account);
        Guest guest = freshGuestSession();
        Fixture guestLive = liveFixture(new TestUser(null, guest.accessToken(), "Ravi", null));
        return new Conflict(account, registration.path("refreshToken"), guest, accountLive, guestLive);
    }

    /** The guest's login attempt: /login (expects 202), then the /login/verify response. */
    private static Response attemptLogin(Guest guest, String phone) {
        sleepMillis(RESEND_PAUSE_MS);
        String challenge = sendLogin(guest.accessToken(), phone).then().statusCode(202).extract().path("challengeId");
        return sendLoginVerify(guest.accessToken(), challenge, latestCode(phone));
    }

    // ------------------------------------------------------------------ AC-3 / BR-4

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void bothHavingALiveAuctionRefusesTheLoginWith409() {
        Conflict c = bothLive();

        Response refused = attemptLogin(c.guest(), c.account().phone());

        assertProblem(refused, 409, "GUEST_MERGE_LIVE_CONFLICT");
        assertThat(refused.asString()).doesNotContain("accessToken").doesNotContain(c.account().phone());
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void bothLiveAuctionsAreUnchangedAfterTheRefusal() {
        Conflict c = bothLive();
        long accountVersion = c.accountLive().version();
        long guestVersion = c.guestLive().version();

        attemptLogin(c.guest(), c.account().phone()).then().statusCode(409);

        waitOutMoveWindow();
        assertStillLive(c.accountLive().id(), accountVersion);
        assertStillLive(c.guestLive().id(), guestVersion);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void afterTheRefusalTheGuestStillOwnsItsAuctionAndIsStillAGuest() {
        Conflict c = bothLive();

        attemptLogin(c.guest(), c.account().phone()).then().statusCode(409);

        waitOutMoveWindow();
        me(c.guest().accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(c.guest().accessToken(), c.guestLive().id())).isTrue();
        assertThat(listedIds(c.guest().accessToken())).containsExactly(c.guestLive().id());
        assertProblem(postAuction(c.guest().accessToken(), validCreateBody()), 409, "GUEST_AUCTION_LIMIT");
        refresh(c.guest().refreshToken()).then().statusCode(200);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void afterTheRefusalTheAccountStillOwnsOnlyItsOwnAuctionAndIsStillSignedIn() {
        Conflict c = bothLive();

        attemptLogin(c.guest(), c.account().phone()).then().statusCode(409);

        waitOutMoveWindow();
        // "nothing changes" (question 4): the account's own session is not replaced by a refused login
        refresh(c.accountRefresh()).then().statusCode(200);
        assertThat(listedIds(c.account().accessToken())).containsExactly(c.accountLive().id());
        assertThat(canManage(c.account().accessToken(), c.guestLive().id())).isFalse();
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void theLoginRequestItselfIsAcceptedAndTheRefusalComesAtVerify() {
        Conflict c = bothLive();
        sleepMillis(RESEND_PAUSE_MS);

        Response start = sendLogin(c.guest().accessToken(), c.account().phone());

        start.then().statusCode(202);
        Response refused = sendLoginVerify(c.guest().accessToken(), start.path("challengeId"), latestCode(c.account().phone()));
        assertProblem(refused, 409, "GUEST_MERGE_LIVE_CONFLICT");
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void theRefusedCodeIsUsedUpEvenOnceTheConflictIsGone() {
        Conflict c = bothLive();
        sleepMillis(RESEND_PAUSE_MS);
        String challenge = sendLogin(c.guest().accessToken(), c.account().phone())
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        String code = latestCode(c.account().phone());
        sendLoginVerify(c.guest().accessToken(), challenge, code).then().statusCode(409);
        complete(c.guest().accessToken(), c.guestLive().id()).then().statusCode(200);

        Response again = sendLoginVerify(c.guest().accessToken(), challenge, code);

        // the story names no error code for a used-up code: a 401 refusal without a session
        assertThat(again.statusCode()).isEqualTo(401);
        assertThat(again.asString()).doesNotContain("accessToken");
        assertThat(canManage(c.guest().accessToken(), c.guestLive().id())).isTrue();
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void aSecondAttemptIsRefusedAgain() {
        Conflict c = bothLive();
        attemptLogin(c.guest(), c.account().phone()).then().statusCode(409);

        Response again = attemptLogin(c.guest(), c.account().phone());

        assertProblem(again, 409, "GUEST_MERGE_LIVE_CONFLICT");
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void onceTheGuestsAuctionIsCompletedTheLoginMergesBothAuctions() {
        Conflict c = bothLive();
        attemptLogin(c.guest(), c.account().phone()).then().statusCode(409);
        complete(c.guest().accessToken(), c.guestLive().id()).then().statusCode(200);

        Response login = loginWith(c.guest().accessToken(), c.account().phone());

        login.then().statusCode(200);
        awaitManages(login.path("accessToken"), c.guestLive().id(), c.accountLive().id());
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void onceTheAccountsAuctionIsCompletedTheLoginMergesTheGuestsLiveAuction() {
        Conflict c = bothLive();
        complete(c.account().accessToken(), c.accountLive().id()).then().statusCode(200);

        Response login = loginWith(c.guest().accessToken(), c.account().phone());

        login.then().statusCode(200);
        awaitManages(login.path("accessToken"), c.guestLive().id(), c.accountLive().id());
    }

    @Test
    @Tag("AC-3")
    @Tag("AC-4")
    @Tag("EDGE")
    void theAccountCanStillLogInWithoutTheGuestToken() {
        Conflict c = bothLive();
        attemptLogin(c.guest(), c.account().phone()).then().statusCode(409);

        Response plain = loginWith(null, c.account().phone());

        plain.then().statusCode(200);
        assertThat(listedIds(plain.path("accessToken"))).containsExactly(c.accountLive().id());
    }
}
