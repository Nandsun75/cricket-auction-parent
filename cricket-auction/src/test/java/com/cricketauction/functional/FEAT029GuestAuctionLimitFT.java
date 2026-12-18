package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.GuestTestHelper.freshGuest;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-029 BR-3 / AC-2..AC-4: a guest can do what an auctioneer can, but owns at most one auction that is not
 * COMPLETED (409 GUEST_AUCTION_LIMIT). Every test uses fresh guests (one-auction limit is per guest).
 */
@Tag("FEAT-029")
class FEAT029GuestAuctionLimitFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    void guestCreatesAnAuctionAndOwnsIt() {
        TestUser guest = freshGuest();

        Response created = postAuction(guest.accessToken(), validCreateBody());

        created.then().statusCode(201).body("status", equalTo("DRAFT"));
        String id = created.path("id");
        getAuction(guest.accessToken(), id).then().statusCode(200).body("canManage", equalTo(true));
        listAuctions(guest.accessToken())
                .then()
                .statusCode(200)
                .body("items[*].id", contains(id))
                .body("totalElements", equalTo(1));
    }

    @Test
    @Tag("AC-2")
    void otherUsersCannotManageTheGuestsAuction() {
        TestUser guest = freshGuest();
        String id = createAuctionId(guest.accessToken(), validCreateBody());

        getAuction(registerAuctioneer(), id).then().statusCode(200).body("canManage", equalTo(false));
        getAuction(freshGuest().accessToken(), id).then().statusCode(200).body("canManage", equalTo(false));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void guestEditsTheirAuctionLikeAnAuctioneer() {
        TestUser guest = freshGuest();
        Map<String, Object> body = validCreateBody();
        String id = createAuctionId(guest.accessToken(), body);
        Map<String, Object> edit = editBody(body, 0);
        edit.put("name", "Guest Cup Renamed");

        putAuction(guest.accessToken(), id, edit)
                .then()
                .statusCode(200)
                .body("name", equalTo("Guest Cup Renamed"))
                .body("version", equalTo(1));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void guestRunsAnAuctionThroughStartAndCompleteLikeAnAuctioneer() {
        // teams, owner acceptance, players, start and complete, all driven with the guest's token
        Fixture f = completedFixture(freshGuest());

        getAuction(f.token(), f.id()).then().statusCode(200).body("status", equalTo("COMPLETED"));
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void aRefusedCreateDoesNotUseUpTheGuestsOneAuction() {
        TestUser guest = freshGuest();
        Map<String, Object> invalid = validCreateBody();
        invalid.remove("name");
        Response refused = postAuction(guest.accessToken(), invalid);
        assertThat(refused.statusCode()).isBetween(400, 499).isNotEqualTo(409);

        postAuction(guest.accessToken(), validCreateBody()).then().statusCode(201);
    }

    // ------------------------------------------------------------------ AC-3

    @Test
    @Tag("AC-3")
    void guestWithADraftAuctionCannotCreateAnother() {
        TestUser guest = freshGuest();
        String first = createAuctionId(guest.accessToken(), validCreateBody());

        Response second = postAuction(guest.accessToken(), validCreateBody());

        assertProblem(second, 409, "GUEST_AUCTION_LIMIT");
        listAuctions(guest.accessToken())
                .then()
                .statusCode(200)
                .body("items[*].id", contains(first))
                .body("totalElements", equalTo(1));
    }

    @Test
    @Tag("AC-3")
    void guestWithALiveAuctionCannotCreateAnother() {
        Fixture live = liveFixture(freshGuest());

        Response second = postAuction(live.token(), validCreateBody());

        assertProblem(second, 409, "GUEST_AUCTION_LIMIT");
        listAuctions(live.token()).then().statusCode(200).body("totalElements", equalTo(1));
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void repeatedAttemptsKeepBeingRefused() {
        TestUser guest = freshGuest();
        createAuctionId(guest.accessToken(), validCreateBody());

        assertProblem(postAuction(guest.accessToken(), validCreateBody()), 409, "GUEST_AUCTION_LIMIT");
        assertProblem(postAuction(guest.accessToken(), validCreateBody()), 409, "GUEST_AUCTION_LIMIT");
        listAuctions(guest.accessToken()).then().statusCode(200).body("totalElements", equalTo(1));
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void twoSimultaneousCreatesByOneGuestGiveExactlyOneAuction() throws Exception {
        TestUser guest = freshGuest();

        List<Response> responses = together(
                () -> postAuction(guest.accessToken(), validCreateBody()),
                () -> postAuction(guest.accessToken(), validCreateBody()));

        List<Integer> statuses = responses.stream().map(Response::statusCode).sorted().toList();
        assertThat(statuses).containsExactly(201, 409);
        Response refused = responses.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow();
        assertProblem(refused, 409, "GUEST_AUCTION_LIMIT");
        listAuctions(guest.accessToken()).then().statusCode(200).body("totalElements", equalTo(1));
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void afterDeletingTheirDraftTheGuestCanCreateAgain() {
        TestUser guest = freshGuest();
        String first = createAuctionId(guest.accessToken(), validCreateBody());
        deleteAuction(guest.accessToken(), first).then().statusCode(204);

        postAuction(guest.accessToken(), validCreateBody()).then().statusCode(201);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void theLimitIsPerGuestNotShared() {
        TestUser a = freshGuest();
        TestUser b = freshGuest();
        createAuctionId(a.accessToken(), validCreateBody());

        postAuction(b.accessToken(), validCreateBody()).then().statusCode(201);
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void aRegisteredAuctioneerIsNotLimitedToOneAuction() {
        String token = registerAuctioneer();
        createAuctionId(token, validCreateBody());

        postAuction(token, validCreateBody()).then().statusCode(201);
        listAuctions(token).then().statusCode(200).body("totalElements", equalTo(2));
    }

    // ------------------------------------------------------------------ AC-4

    @Test
    @Tag("AC-4")
    void guestWhoseOnlyAuctionIsCompletedCanCreateAnother() {
        Fixture done = completedFixture(freshGuest());

        Response next = postAuction(done.token(), validCreateBody());

        next.then().statusCode(201).body("status", equalTo("DRAFT"));
        listAuctions(done.token())
                .then()
                .statusCode(200)
                .body("totalElements", equalTo(2))
                .body("items[*].id", hasItem(done.id()))
                .body("items[*].id", hasItem((String) next.path("id")));
    }

    @Test
    @Tag("AC-4")
    @Tag("AC-3")
    void afterACompletedAuctionTheNewDraftCountsAgainstTheLimit() {
        Fixture done = completedFixture(freshGuest());
        createAuctionId(done.token(), validCreateBody());

        Response third = postAuction(done.token(), validCreateBody());

        assertProblem(third, 409, "GUEST_AUCTION_LIMIT");
    }
}
