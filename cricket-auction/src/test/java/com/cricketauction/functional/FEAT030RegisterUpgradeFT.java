package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.GuestTestHelper.me;
import static com.cricketauction.functional.GuestUpgradeTestHelper.REGISTER;
import static com.cricketauction.functional.GuestUpgradeTestHelper.canManage;
import static com.cricketauction.functional.GuestUpgradeTestHelper.freshGuestSession;
import static com.cricketauction.functional.GuestUpgradeTestHelper.listedIds;
import static com.cricketauction.functional.GuestUpgradeTestHelper.loginWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendRegister;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sendRegisterVerify;
import static com.cricketauction.functional.GuestUpgradeTestHelper.registerBody;
import static com.cricketauction.functional.GuestUpgradeTestHelper.registerWith;
import static com.cricketauction.functional.GuestUpgradeTestHelper.sub;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.GuestUpgradeTestHelper.Guest;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-030 BR-1, BR-2, BR-5 and AC-1: a guest who registers a new phone while holding their guest token becomes a
 * registered user with the same user id and keeps their auctions. The guest token is sent on both /register and
 * /register/verify (the API contract lets both carry it).
 */
@Tag("FEAT-030")
class FEAT030RegisterUpgradeFT extends GuestUpgradeTestBase {

    // ------------------------------------------------------------------ AC-1 / BR-2

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void guestWithADraftRegistersANewPhoneAndKeepsTheSameUserIdAndTheAuction() {
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String phone = freshPhone();

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", phone);

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(access).isNotBlank();
        assertThat(verified.path("refreshToken").toString()).isNotBlank();
        assertThat(sub(access)).isEqualTo(guest.userId());
        assertThat(canManage(access, auctionId)).isTrue();
        assertThat(listedIds(access)).containsExactly(auctionId);
        getAuction(access, auctionId).then().statusCode(200).body("status", equalTo("DRAFT"));
    }

    @Test
    @Tag("AC-1")
    void theUpgradedSessionIsARegisteredNotAGuestSession() {
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());
        String phone = freshPhone();

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", phone);

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        Response me = me(access);
        me.then().statusCode(200).body("guest", equalTo(false));
        assertThat((Object) me.path("phone")).isNotNull();
        FunctionalTestSupport.Claims claims = jwtPayload(access);
        assertThat(claims.list("roles")).containsExactly("AUCTIONEER");
        assertThat(claims.raw()).doesNotContain("\"guest\":true");
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void theRegisterResponseIsUnchangedWhenAGuestTokenIsSent() {
        Guest guest = freshGuestSession();

        Response withToken = sendRegister(guest.accessToken(), registerBody("Asha", "Rao", freshPhone()));
        Response without = sendRegister(null, registerBody("Asha", "Rao", freshPhone()));

        withToken.then().statusCode(202);
        without.then().statusCode(202);
        Map<String, Object> a = withToken.path("$");
        Map<String, Object> b = without.path("$");
        assertThat(a.keySet()).isEqualTo(b.keySet());
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void theVerifyResponseHasTheSameShapeAsAPlainRegistration() {
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());

        Response upgraded = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone());
        Response plain = registerUser("Asha", "Rao", freshPhone());

        upgraded.then().statusCode(201);
        plain.then().statusCode(201);
        Map<String, Object> a = upgraded.path("$");
        Map<String, Object> b = plain.path("$");
        assertThat(a.keySet()).isEqualTo(b.keySet());
        assertThat(a.get("tokenType")).isEqualTo(b.get("tokenType"));
        assertThat(a.get("expiresIn")).isEqualTo(b.get("expiresIn"));
    }

    @Test
    @Tag("BR-2")
    void guestWithALiveAuctionRegistersAndStillOwnsTheLiveAuction() {
        Guest guest = freshGuestSession();
        Fixture live = liveFixture(new TestUser(null, guest.accessToken(), "Ravi", null));

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(guest.userId());
        getAuction(access, live.id())
                .then()
                .statusCode(200)
                .body("status", equalTo("LIVE"))
                .body("canManage", equalTo(true));
    }

    @Test
    @Tag("BR-2")
    @Tag("EDGE")
    void guestWithACompletedAndADraftAuctionKeepsBoth() {
        Guest guest = freshGuestSession();
        Fixture completed = completedFixture(new TestUser(null, guest.accessToken(), "Ravi", null));
        String draft = createAuctionId(guest.accessToken(), validCreateBody());

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(listedIds(access)).containsExactlyInAnyOrder(completed.id(), draft);
        assertThat(canManage(access, completed.id())).isTrue();
        assertThat(canManage(access, draft)).isTrue();
    }

    @Test
    @Tag("BR-2")
    @Tag("EDGE")
    void guestWithoutAnyAuctionRegistersWithTheSameUserIdAndAnEmptyList() {
        Guest guest = freshGuestSession();

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone());

        verified.then().statusCode(201);
        String access = verified.path("accessToken");
        assertThat(sub(access)).isEqualTo(guest.userId());
        assertThat(listedIds(access)).isEmpty();
    }

    @Test
    @Tag("BR-2")
    @Tag("EDGE")
    void theUpgradedUserCanLaterLogInWithThePhoneAndStillSeesTheAuction() {
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String phone = freshPhone();
        registerWith(guest.accessToken(), "Asha", "Rao", phone).then().statusCode(201);

        Response login = loginWith(null, phone);

        login.then().statusCode(200);
        String access = login.path("accessToken");
        assertThat(sub(access)).isEqualTo(guest.userId());
        assertThat(listedIds(access)).containsExactly(auctionId);
        assertThat(canManage(access, auctionId)).isTrue();
    }

    @Test
    @Tag("BR-2")
    @Tag("EDGE")
    void otherUsersStillCannotManageTheUpgradedUsersAuction() {
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        registerWith(guest.accessToken(), "Asha", "Rao", freshPhone()).then().statusCode(201);

        String stranger = AuctionTestHelper.registerAuctioneer();

        assertThat(canManage(stranger, auctionId)).isFalse();
    }

    // ------------------------------------------------------------------ questions 2, 3 and 7 (agreed 2026-12-19)

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void afterRegisteringTheOldGuestAccessTokenNoLongerWorks() {
        // question 2: the guest session ends on upgrade, as AC-2 says for login; question 3: 401 UNAUTHENTICATED
        Guest guest = freshGuestSession();
        createAuctionId(guest.accessToken(), validCreateBody());

        registerWith(guest.accessToken(), "Asha", "Rao", freshPhone()).then().statusCode(201);

        assertProblem(me(guest.accessToken()), 401, "UNAUTHENTICATED");
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void afterRegisteringTheOldGuestRefreshTokenNoLongerWorks() {
        // accepted by the user (2026-12-19): the same user is now on a new session, so 401 SESSION_REPLACED
        // (after a login merge the guest is gone and it is INVALID_REFRESH_TOKEN, see FEAT030LoginMergeFT)
        Guest guest = freshGuestSession();

        registerWith(guest.accessToken(), "Asha", "Rao", freshPhone()).then().statusCode(201);

        assertProblem(refresh(guest.refreshToken()), 401, "SESSION_REPLACED");
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void theNamesTypedAtRegistrationReplaceTheGuestsName() {
        // question 7: the guest opened the session as "Ravi" (no last name); registration names win
        Guest guest = freshGuestSession();
        String phone = freshPhone();

        Response verified = registerWith(guest.accessToken(), "Asha", "Rao", phone);

        verified.then().statusCode(201).body("firstName", equalTo("Asha")).body("lastName", equalTo("Rao"));
        loginWith(null, phone)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Asha"))
                .body("lastName", equalTo("Rao"));
    }

    // ------------------------------------------------------------------ BR-1: the OTP flow works as today

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void aWrongCodeWithAGuestTokenIsRefusedAndTheGuestStaysAGuest() {
        Guest guest = freshGuestSession();
        String auctionId = createAuctionId(guest.accessToken(), validCreateBody());
        String phone = freshPhone();
        String challenge = sendRegister(guest.accessToken(), registerBody("Asha", "Rao", phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");

        Response refused = sendRegisterVerify(guest.accessToken(), challenge, wrongCodeFor(latestCode(phone)));

        assertProblem(refused, 401, "INVALID_OTP");
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
        assertThat(canManage(guest.accessToken(), auctionId)).isTrue();
        assertProblem(postAuction(guest.accessToken(), validCreateBody()), 409, "GUEST_AUCTION_LIMIT");
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void anInvalidPhoneWithAGuestTokenIsRefusedAsToday() {
        Guest guest = freshGuestSession();

        Response refused = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + guest.accessToken())
                .body(Map.of("firstName", "Asha", "phone", "5876543210"))
                .post(REGISTER);

        assertProblem(refused, 400, "INVALID_PHONE_NUMBER");
        me(guest.accessToken()).then().statusCode(200).body("guest", equalTo(true));
    }

    // ------------------------------------------------------------------ BR-5

    @Test
    @Tag("BR-5")
    void afterRegisteringTheOneAuctionGuestLimitNoLongerApplies() {
        Guest guest = freshGuestSession();
        String first = createAuctionId(guest.accessToken(), validCreateBody());
        assertProblem(postAuction(guest.accessToken(), validCreateBody()), 409, "GUEST_AUCTION_LIMIT");

        String access = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone())
                .then()
                .statusCode(201)
                .extract()
                .path("accessToken");

        Response second = postAuction(access, validCreateBody());
        second.then().statusCode(201);
        assertThat(listedIds(access)).containsExactlyInAnyOrder(first, second.path("id"));
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void afterRegisteringWithALiveAuctionTheUserCanCreateMoreDrafts() {
        Guest guest = freshGuestSession();
        liveFixture(new TestUser(null, guest.accessToken(), "Ravi", null));

        String access = registerWith(guest.accessToken(), "Asha", "Rao", freshPhone())
                .then()
                .statusCode(201)
                .extract()
                .path("accessToken");

        postAuction(access, validCreateBody()).then().statusCode(201);
        postAuction(access, validCreateBody()).then().statusCode(201);
    }
}
