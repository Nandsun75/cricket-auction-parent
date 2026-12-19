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
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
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
 * with 409 GUEST_MERGE_LIVE_CONFLICT and nothing changes. The story says "when the guest logs in", so the refusal
 * is accepted at /login or at /login/verify (which step is pending question 4; the design says verify).
 */
@Tag("FEAT-030")
class FEAT030LiveConflictFT extends GuestUpgradeTestBase {

    private record Conflict(TestUser account, Guest guest, Fixture accountLive, Fixture guestLive) {}

    private static Conflict bothLive() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Fixture accountLive = liveFixture(account);
        Guest guest = freshGuestSession();
        Fixture guestLive = liveFixture(new TestUser(null, guest.accessToken(), "Ravi", null));
        return new Conflict(account, guest, accountLive, guestLive);
    }

    /** The guest's login attempt: the 409 at /login if refused there, otherwise the /login/verify response. */
    private static Response attemptLogin(Guest guest, String phone) {
        sleepMillis(RESEND_PAUSE_MS);
        Response start = sendLogin(guest.accessToken(), phone);
        if (start.statusCode() == 409) {
            return start;
        }
        start.then().statusCode(202);
        return sendLoginVerify(guest.accessToken(), start.path("challengeId"), latestCode(phone));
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
        // "nothing changes": the account's own session is not replaced by a refused login
        me(c.account().accessToken()).then().statusCode(200);
        assertThat(listedIds(c.account().accessToken())).containsExactly(c.accountLive().id());
        assertThat(canManage(c.account().accessToken(), c.guestLive().id())).isFalse();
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
