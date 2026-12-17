package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertPlayerOnlyItem;
import static com.cricketauction.functional.PlayerLinkTestHelper.draftAuction;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerLinkTestHelper.player;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPhoto;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.PlayerLinkTestHelper.CreatedAuction;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-021 AC-7 (BR-6, E1-Q97): a linked player only views. Every write of the auction, its teams and its players,
 * their own player row included, answers 403 NOT_AUCTION_OWNER and changes nothing; reads answer 200 as for any
 * other user, without player phones.
 */
@Tag("FEAT-021")
class FEAT021ViewOnlyFT extends FunctionalTestBase {

    private record Fixture(TestUser a, TestUser p, TestUser o1, CreatedAuction a1, long virat, long t1) {
        String id() {
            return a1.id();
        }

        String token() {
            return p.accessToken();
        }
    }

    private static Fixture fixture() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser p = registerUserAccount("Virat", "Kohli");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        CreatedAuction a1 = draftAuction(a, 48);
        long virat = addPlayer(a, a1.id(), "Virat", p.phone());
        long t1 = createTeamId(a.accessToken(), a1.id(), "Hyderabad Hawks", o1.phone());
        assertPlayerOnlyItem(itemFor(p, a1.id()));
        return new Fixture(a, p, o1, a1, virat, t1);
    }

    private static void assertNotOwner(Response response) {
        response.then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-7 writes listed by the story

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotEditTheAuction() {
        Fixture f = fixture();
        Map<String, Object> body = editBody(f.a1().body(), f.a1().version());
        body.put("name", "Taken Over League");

        assertNotOwner(putAuction(f.token(), f.id(), body));

        Response after = getAuction(f.a().accessToken(), f.id());
        after.then().statusCode(200).body("name", equalTo(f.a1().body().get("name")));
        assertThat(((Number) after.path("version")).intValue()).isEqualTo(f.a1().version());
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotAddATeam() {
        Fixture f = fixture();
        TestUser o2 = registerUserAccount("Suresh", "Reddy");

        assertNotOwner(postTeam(f.token(), f.id(), teamBody("Player Picks", o2.phone())));

        List<Object> teams = listTeams(f.id()).then().statusCode(200).extract().path("$[*].id");
        assertThat(teams).hasSize(1);
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotAddAPlayer() {
        Fixture f = fixture();

        assertNotOwner(postPlayer(f.token(), f.id(), player("Friend", null)));

        List<Object> players = listPlayers(f.id()).then().statusCode(200).extract().path("$[*].id");
        assertThat(players).hasSize(1);
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotEditOwnPlayerRow() {
        Fixture f = fixture();
        Map<String, Object> body = editPlayerBody(player("Captain", f.p().phone()), 0);

        assertNotOwner(putPlayer(f.token(), f.id(), f.virat(), body));

        getPlayer(f.a().accessToken(), f.id(), f.virat())
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Virat"))
                .body("version", equalTo(0));
        assertPlayerOnlyItem(itemFor(f.p(), f.id()));
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotRemoveOwnPhone() {
        Fixture f = fixture();

        assertNotOwner(putPlayer(f.token(), f.id(), f.virat(), editPlayerBody(player("Virat", null), 0)));

        getPlayer(f.a().accessToken(), f.id(), f.virat()).then().statusCode(200).body("phone", equalTo(f.p().phone()));
        assertPlayerOnlyItem(itemFor(f.p(), f.id()));
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotDeleteOwnPlayerRow() {
        Fixture f = fixture();

        assertNotOwner(deletePlayer(f.token(), f.id(), f.virat()));

        getPlayer(f.id(), f.virat()).then().statusCode(200);
        assertPlayerOnlyItem(itemFor(f.p(), f.id()));
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerCannotUploadOwnPhoto() {
        Fixture f = fixture();

        assertNotOwner(putPhoto(f.token(), f.id(), f.virat(), validSmallJpeg(), "me.jpg", "image/jpeg"));

        getPlayer(f.id(), f.virat()).then().statusCode(200).body("photoUrl", equalTo(null));
        getPhoto(f.id(), f.virat()).then().statusCode(404);
    }

    // ------------------------------------------------------------------ BR-6: every other write

    @Test
    @Tag("BR-6")
    void linkedPlayerCannotDeleteTheAuction() {
        Fixture f = fixture();

        assertNotOwner(deleteAuction(f.token(), f.id()));

        getAuction(f.id()).then().statusCode(200);
        assertPlayerOnlyItem(itemFor(f.p(), f.id()));
    }

    @Test
    @Tag("BR-6")
    void linkedPlayerCannotEditATeam() {
        Fixture f = fixture();
        int version = getTeam(f.a().accessToken(), f.id(), f.t1()).then().statusCode(200).extract().path("version");

        assertNotOwner(putTeam(f.token(), f.id(), f.t1(), editTeamBody("Renamed", f.o1().phone(), version)));

        getTeam(f.id(), f.t1()).then().statusCode(200).body("name", equalTo("Hyderabad Hawks"));
    }

    @Test
    @Tag("BR-6")
    void linkedPlayerCannotDeleteATeam() {
        Fixture f = fixture();

        assertNotOwner(deleteTeam(f.token(), f.id(), f.t1()));

        getTeam(f.id(), f.t1()).then().statusCode(200);
    }

    @Test
    @Tag("BR-6")
    void linkedPlayerCannotEditOrDeleteAnotherPlayer() {
        Fixture f = fixture();
        long other = addPlayer(f.a(), f.id(), "Rahul", null);

        assertNotOwner(putPlayer(f.token(), f.id(), other, editPlayerBody(player("Changed", null), 0)));
        assertNotOwner(deletePlayer(f.token(), f.id(), other));

        getPlayer(f.id(), other).then().statusCode(200).body("firstName", equalTo("Rahul"));
    }

    @Test
    @Tag("BR-6")
    void linkedPlayerWhoIsAlsoTeamOwnerStillCannotWrite() {
        Fixture f = fixture();
        addPlayer(f.a(), f.id(), "Ravi", f.o1().phone());
        assertThat(itemFor(f.o1(), f.id()).get("myRoles")).isEqualTo(List.of("TEAM_OWNER", "PLAYER"));

        assertNotOwner(postPlayer(f.o1().accessToken(), f.id(), player("Mate", null)));
    }

    // ------------------------------------------------------------------ AC-7 reads

    @Test
    @Tag("AC-7")
    void linkedPlayerReadsTheAuctionTeamsAndPlayersWithoutPhones() {
        Fixture f = fixture();

        getAuction(f.token(), f.id()).then().statusCode(200).body("id", equalTo(f.id()));
        listTeams(f.token(), f.id()).then().statusCode(200);
        getTeam(f.token(), f.id(), f.t1()).then().statusCode(200);

        List<Map<String, Object>> players = listPlayers(f.token(), f.id()).then().statusCode(200).extract().path("$");
        assertThat(players).hasSize(1);
        assertThat(players.get(0)).doesNotContainKey("phone");

        Map<String, Object> own = getPlayer(f.token(), f.id(), f.virat()).then().statusCode(200).extract().path("$");
        assertThat(own).doesNotContainKey("phone");
    }

    @Test
    @Tag("AC-7")
    void linkedPlayerSeesTheSameAsAnyOtherLoggedInUser() {
        Fixture f = fixture();
        TestUser stranger = registerUserAccount("Kiran", "Das");

        Map<String, Object> asPlayer = getPlayer(f.token(), f.id(), f.virat()).then().extract().path("$");
        Map<String, Object> asStranger =
                getPlayer(stranger.accessToken(), f.id(), f.virat()).then().statusCode(200).extract().path("$");
        assertThat(asPlayer).isEqualTo(asStranger);

        Map<String, Object> auctionAsPlayer = getAuction(f.token(), f.id()).then().extract().path("$");
        Map<String, Object> auctionAsStranger =
                getAuction(stranger.accessToken(), f.id()).then().statusCode(200).extract().path("$");
        assertThat(auctionAsPlayer.keySet()).isEqualTo(auctionAsStranger.keySet());
    }
}
