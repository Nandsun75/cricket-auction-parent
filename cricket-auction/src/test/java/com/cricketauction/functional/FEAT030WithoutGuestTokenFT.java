package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.GuestTestHelper.me;
import static com.cricketauction.functional.GuestUpgradeTestHelper.canManage;
import static com.cricketauction.functional.GuestUpgradeTestHelper.expiredCopy;
import static com.cricketauction.functional.GuestUpgradeTestHelper.freshGuestSession;
import static com.cricketauction.functional.GuestUpgradeTestHelper.listedIds;
import static com.cricketauction.functional.GuestUpgradeTestHelper.loginWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.registerWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sub;
import static com.cricketauction.functional.GuestUpgradeTestHelper.waitOutMoveWindow;
import static com.cricketauction.functional.GuestUpgradeTestHelper.wrongKeyCopy;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.GuestUpgradeTestHelper.Guest;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-030 AC-4 and AC-5: without a guest token register and login behave exactly as today; an expired or invalid
 * guest token is handled as if none was sent (a new user on register, nothing moved on login).
 */
@Tag("FEAT-030")
class FEAT030WithoutGuestTokenFT extends GuestUpgradeTestBase {

    /** The kinds of invalid guest token, built from a real guest's token. */
    private static String badToken(String kind, Guest guest) throws Exception {
        return switch (kind) {
            case "expired" -> expiredCopy(guest.accessToken());
            case "wrongKey" -> wrongKeyCopy(guest.accessToken());
            case "malformed" -> "not-a-jwt";
            case "tampered" -> LiveLotTestHelper.alteredPayloadToken(guest.accessToken());
            default -> throw new IllegalArgumentException(kind);
        };
    }

    // ------------------------------------------------------------------ AC-4

    @Test
    @Tag("AC-4")
    void registerWithoutAGuestTokenCreatesANewRegisteredUserAsToday() {
        Response verified = registerWith(null, "Asha", "Rao", freshPhone());

        verified.then()
                .statusCode(201)
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(900));
        String access = verified.path("accessToken");
        me(access).then().statusCode(200).body("guest", equalTo(false));
        assertThat(listedIds(access)).isEmpty();
    }

    @Test
    @Tag("AC-4")
    void loginWithoutAGuestTokenGivesTheAccountsSessionAndItsAuctionsAsToday() {
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountDraft = createAuctionId(account.accessToken(), validCreateBody());

        Response login = loginWith(null, account.phone());

        login.then()
                .statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .body("firstName", equalTo("Asha"))
                .body("lastName", equalTo("Rao"));
        String access = login.path("accessToken");
        assertThat(sub(access)).isEqualTo(sub(account.accessToken()));
        assertThat(listedIds(access)).containsExactly(accountDraft);
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void aGuestsAuctionStaysWithTheGuestWhenSomeoneLogsInWithoutAToken() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());

        Response login = loginWith(null, account.phone());

        login.then().statusCode(200);
        waitOutMoveWindow();
        assertThat(listedIds(login.path("accessToken"))).doesNotContain(guestDraft);
        assertThat(canManage(guest.accessToken(), guestDraft)).isTrue();
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
    }

    // ------------------------------------------------------------------ AC-5 on register

    @ParameterizedTest(name = "{0} guest token")
    @Tag("AC-5")
    @ValueSource(strings = {"expired", "wrongKey", "malformed", "tampered"})
    void registerWithAnInvalidGuestTokenCreatesANewUserAndLeavesTheGuestAlone(String kind) throws Exception {
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        String bad = badToken(kind, guest);

        Response verified = registerWith(bad, "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isNotEqualTo(guest.userId());
        assertThat(listedIds(access)).isEmpty();
        assertThat(canManage(access, guestDraft)).isFalse();
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(guest.accessToken(), guestDraft)).isTrue();
    }

    // ------------------------------------------------------------------ AC-5 on login

    @ParameterizedTest(name = "{0} guest token")
    @Tag("AC-5")
    @ValueSource(strings = {"expired", "wrongKey", "malformed", "tampered"})
    void loginWithAnInvalidGuestTokenMovesNothing(String kind) throws Exception {
        TestUser account = registerUserAccount("Asha", "Rao");
        String accountDraft = createAuctionId(account.accessToken(), validCreateBody());
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        String bad = badToken(kind, guest);

        Response login = loginWith(bad, account.phone());

        login.then().statusCode(200);
        String access = login.path("accessToken");
        assertThat(sub(access)).isEqualTo(sub(account.accessToken()));
        waitOutMoveWindow();
        List<String> listed = listedIds(access);
        assertThat(listed).containsExactly(accountDraft);
        assertThat(canManage(access, guestDraft)).isFalse();
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(guest.accessToken(), guestDraft)).isTrue();
    }

    // accepted by the user (2026-12-19): a logged-out guest's access token is still valid until it expires, as on
    // every other endpoint, so it still upgrades or merges the guest

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aLoggedOutGuestsAccessTokenStillUpgradesOnRegister() {
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        logout(guest.accessToken(), guest.refreshToken()).then().statusCode(204);

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(guest.userId());
        assertThat(canManage(access, guestDraft)).isTrue();
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aLoggedOutGuestsAccessTokenStillMergesOnLogin() {
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        String guestDraft = createAuctionId(guest.accessToken(), validCreateBody());
        logout(guest.accessToken(), guest.refreshToken()).then().statusCode(204);

        Response login = loginWith(guest.accessToken(), account.phone());

        login.then().statusCode(200);
        GuestUpgradeTestHelper.awaitManages(login.path("accessToken"), guestDraft);
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void anEmptyBearerIsHandledAsNoGuestToken() {
        Response verified = registerWith("", "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        me(verified.path("accessToken")).then().statusCode(200).body("guest", equalTo(false));
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void theGuestTokenOfAGuestAlreadyMergedIsHandledAsNoGuestToken() {
        // the first login merges the guest; its token is then invalid, so a later register with it is a plain one
        TestUser account = registerUserAccount("Asha", "Rao");
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());
        loginWith(guest.accessToken(), account.phone()).then().statusCode(200);

        Response verified = registerWith(guest.accessToken(), "Kiran", "Das", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isNotEqualTo(guest.userId()).isNotEqualTo(sub(account.accessToken()));
        assertThat(listedIds(access)).isEmpty();
    }
}
