package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.GuestTestHelper.me;
import static com.cricketauction.functional.GuestUpgradeTestHelper.awaitManages;
import static com.cricketauction.functional.GuestUpgradeTestHelper.canManage;
import static com.cricketauction.functional.GuestUpgradeTestHelper.freshGuestSession;
import static com.cricketauction.functional.GuestUpgradeTestHelper.listedIds;
import static com.cricketauction.functional.GuestUpgradeTestHelper.loginWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendLogin;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendLoginVerify;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sub;
import static com.cricketauction.functional.GuestUpgradeTestHelper.waitOutMoveWindow;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.GuestUpgradeTestHelper.Guest;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-030 BR-3, BR-5, AC-2 and AC-6: a guest who logs in to an existing account while holding their guest token
 * hands their auctions to that account; the guest user and its sessions go. The guest token is sent on both /login
 * and /login/verify. The move happens after commit, so ownership checks allow a few seconds.
 */
@Tag("FEAT-030")
class FEAT030LoginMergeFT extends GuestUpgradeTestBase {

    private static TestUser asUser(Guest guest) {
        return new TestUser(null, guest.accessToken(), "Ravi", null);
    }

    // ------------------------------------------------------------------ AC-2 / BR-3

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void guestLogsInToAnExistingAccountAndTheAuctionNowBelongsToThatAccount() {
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountId = sub(account.accessToken());
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then().statusCode(200);
        String access = login.path("accessToken");
        assertThat(sub(access)).isEqualTo(accountId).isNotEqualTo(guest.userId());
        awaitManages(access, auctionId);
        getAuction(access, auctionId).then().statusCode(200).body("status", equalTo("DRAFT"));
    }

    @Test
    @Tag("AC-2")
    void theOldGuestAccessTokenNoLongerWorks() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());

        loginWith(guest.accessToken(), account.phone()).then().statusCode(200);

        // agreed with the user (question 3, 2026-12-19): 401 UNAUTHENTICATED for the access token
        assertProblem(me(guest.accessToken()), 401, "UNAUTHENTICATED");
        assertProblem(postAuction(guest.accessToken(), validCreateBody()), 401, "UNAUTHENTICATED");
    }

    @Test
    @Tag("AC-2")
    void theOldGuestRefreshTokenNoLongerWorks() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());

        loginWith(guest.accessToken(), account.phone()).then().statusCode(200);

        // agreed with the user (question 3, 2026-12-19): 401 INVALID_REFRESH_TOKEN for the refresh token
        assertProblem(refresh(guest.refreshToken()), 401, "INVALID_REFRESH_TOKEN");
    }

    // ------------------------------------------------------------------ question 5: /register with an existing phone

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void guestRegisteringAPhoneThatAlreadyHasAnAccountMergesLikeALogin() {
        // agreed with the user (question 5, 2026-12-19): register for an existing account merges like login
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountId = sub(account.accessToken());
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        sleepMillis(GuestUpgradeTestHelper.RESEND_PAUSE_MS);

        Response verified = GuestUpgradeTestHelper.registerWith(guest.accessToken(), "Kiran", "Das", account.phone());

        verified.then().statusCode(200);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(accountId);
        awaitManages(access, guestDraft);
        assertProblem(me(guest.accessToken()), 401, "UNAUTHENTICATED");
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void guestRegisteringAnExistingPhoneWhenBothAreLiveIsRefusedWith409() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Fixture accountLive = liveFixture(account);
        Guest guest = freshGuestSession();
        Fixture guestLive = liveFixture(asUser(guest));
        sleepMillis(GuestUpgradeTestHelper.RESEND_PAUSE_MS);

        Response refused = GuestUpgradeTestHelper.registerWith(guest.accessToken(), "Kiran", "Das", account.phone());

        assertProblem(refused, 409, "GUEST_MERGE_LIVE_CONFLICT");
        waitOutMoveWindow();
        assertThat(canManage(guest.accessToken(), guestLive.id())).isTrue();
        assertThat(listedIds(account.accessToken())).containsExactly(accountLive.id());
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void theLoginResponseIsTheAccountsSessionWithTheAccountsNames() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then()
                .statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .body("firstName", equalTo("Asha"))
                .body("lastName", equalTo("Rao"));
        me(login.path("accessToken")).then().statusCode(200).body("guest", equalTo(false));
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void theMovedAuctionKeepsItsIdStatusAndTeams() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        Fixture f = CompleteAuctionTestHelper.draftFixture(asUser(guest));
        int teamsBefore = ((List<?>) listTeams(f.id()).path("$")).size();

        String access = loginWith(guest.accessToken(), account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");

        awaitManages(access, f.id());
        getAuction(access, f.id()).then().statusCode(200).body("id", equalTo(f.id())).body("status", equalTo("DRAFT"));
        assertThat(((List<?>) listTeams(f.id()).path("$")).size()).isEqualTo(teamsBefore);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void guestWithALiveAuctionMergesIntoAnAccountWithoutALiveAuction() {
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountDraft = createAuctionId(account.accessToken(), validCreateBody());
        Guest guest = freshGuestSession();
        Fixture live = liveFixture(asUser(guest));

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then().statusCode(200);
        String access = login.path("accessToken");
        awaitManages(access, live.id(), accountDraft);
        getAuction(access, live.id()).then().statusCode(200).body("status", equalTo("LIVE"));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void guestWithADraftMergesIntoAnAccountThatHasALiveAuction() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Fixture accountLive = liveFixture(account);
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then().statusCode(200);
        String access = login.path("accessToken");
        awaitManages(access, guestDraft, accountLive.id());
        getAuction(access, accountLive.id()).then().statusCode(200).body("status", equalTo("LIVE"));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    void guestWithOnlyACompletedAuctionMergesIntoAnAccountThatHasALiveAuction() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Fixture accountLive = liveFixture(account);
        Guest guest = freshGuestSession();
        Fixture guestCompleted = completedFixture(asUser(guest));

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then().statusCode(200);
        awaitManages(login.path("accessToken"), guestCompleted.id(), accountLive.id());
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void guestWithoutAnyAuctionLogsInAndTheAccountsAuctionsAreUnchanged() {
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountDraft = createAuctionId(account.accessToken(), validCreateBody());
        Guest guest = freshGuestSession();

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then().statusCode(200);
        String access = login.path("accessToken");
        waitOutMoveWindow();
        assertThat(listedIds(access)).containsExactly(accountDraft);
        assertProblem(me(guest.accessToken()), 401, "UNAUTHENTICATED");
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void theAccountsEarlierSessionIsReplacedAsForAnyLogin() {
        // FEAT-016 (one active session per user) still applies to a login that merges a guest: the account's earlier
        // refresh token is refused with SESSION_REPLACED, as FEAT-016 tests it
        String phone = freshPhone();
        Response registration = registerUser("Asha", "Rao", phone);
        registration.then().statusCode(201);
        String earlierRefresh = registration.path("refreshToken");
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());

        loginWith(guest.accessToken(), phone).then().statusCode(200);

        assertProblem(refresh(earlierRefresh), 401, "SESSION_REPLACED");
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void otherUsersCannotManageTheMovedAuction() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String access = loginWith(guest.accessToken(), account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");
        awaitManages(access, auctionId);

        assertThat(canManage(AuctionTestHelper.registerAuctioneer(), auctionId)).isFalse();
        assertThat(canManage(freshGuestSession().accessToken(), auctionId)).isFalse();
    }

    // ------------------------------------------------------------------ BR-1: the OTP flow works as today

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void aWrongLoginCodeWithAGuestTokenMovesNothing() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        sleepMillis(GuestUpgradeTestHelper.RESEND_PAUSE_MS);
        String challenge = sendLogin(guest.accessToken(), account.phone())
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");

        Response refused = sendLoginVerify(guest.accessToken(), challenge, wrongCodeFor(latestCode(account.phone())));

        assertProblem(refused, 401, "INVALID_OTP");
        waitOutMoveWindow();
        assertThat(canManage(guest.accessToken(), auctionId)).isTrue();
        assertThat(canManage(account.accessToken(), auctionId)).isFalse();
        assertThat(listedIds(account.accessToken())).doesNotContain(auctionId);
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void loginWithAGuestTokenForAnUnregisteredNumberIsRefusedAsToday() {
        Guest guest = freshGuestSession();

        Response refused = sendLogin(guest.accessToken(), freshPhone());

        assertProblem(refused, 404, "PHONE_NOT_REGISTERED");
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void theMergedGuestsAuctionAppearsInTheAccountsListBesideItsOwn() {
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountDraft = createAuctionId(account.accessToken(), validCreateBody());
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());

        String access = loginWith(guest.accessToken(), account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");

        awaitManages(access, guestDraft);
        assertThat(listedIds(access)).containsExactlyInAnyOrder(accountDraft, guestDraft);
    }

    @Test
    @Tag("AC-6")
    void allTheMergedGuestsAuctionsAppearCompletedAndDraft() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        Fixture completed = completedFixture(asUser(guest));
        String draft = createAuctionId(guest.accessToken(), validCreateBody());

        String access = loginWith(guest.accessToken(), account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");

        awaitManages(access, completed.id(), draft);
        assertThat(listedIds(access)).containsExactlyInAnyOrder(completed.id(), draft);
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void theMergedAuctionsAreStillListedAfterTheNextLogin() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        String first = loginWith(guest.accessToken(), account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");
        awaitManages(first, guestDraft);

        String again = loginWith(null, account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");

        assertThat(listedIds(again)).containsExactly(guestDraft);
    }

    // ------------------------------------------------------------------ BR-5

    @Test
    @Tag("BR-5")
    void afterTheMergeTheAccountCanCreateMoreAuctions() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        String access = loginWith(guest.accessToken(), account.phone())
                .then()
                .statusCode(200)
                .extract()
                .path("accessToken");
        awaitManages(access, guestDraft);

        postAuction(access, validCreateBody()).then().statusCode(201);
        postAuction(access, validCreateBody()).then().statusCode(201);
    }
}
