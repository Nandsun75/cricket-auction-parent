package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.actionItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.body;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.get;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.OwnerInvitationTestHelper.readiness;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-017 AC-11 to AC-16 (BR-10, BR-11): {@code startReadiness} on {@code GET /api/v1/auctions/{id}} in DRAFT for
 * anyone, {@code actionItems} for the auctioneer only on that GET and on their DRAFT list items, including every
 * FEAT-008 suggestion variant of {@code ADD_PLAYERS}; neither on POST / PUT auction responses.
 */
@Tag("FEAT-017")
class FEAT017StartReadinessFT extends FunctionalTestBase {

    private static final List<String> OWNER_NAMES =
            List.of("Ravi", "Suresh", "Kiran", "Mohan", "Gopal", "Vijay");

    /** An auctioneer's DRAFT auction with teams owned by fresh users. */
    private record Setup(TestUser a, String auctionId, List<TestUser> owners, List<Long> teams) {

        String token() {
            return a.accessToken();
        }

        void acceptAll() {
            for (int i = 0; i < teams.size(); i++) {
                accept(owners.get(i).accessToken(), auctionId, teams.get(i)).then().statusCode(200);
            }
        }
    }

    private static Setup setup(int m, int maxPerTeam, int teamCount, int players) {
        TestUser a = registerUserAccount("Asha", "Rao");
        String auctionId = createAuction(a, m, maxPerTeam);
        List<TestUser> owners = new ArrayList<>();
        List<Long> teams = new ArrayList<>();
        for (int i = 0; i < teamCount; i++) {
            TestUser owner = registerUserAccount(OWNER_NAMES.get(i), "Kumar");
            owners.add(owner);
            teams.add(createTeamId(a.accessToken(), auctionId, "Team " + OWNER_NAMES.get(i), owner.phone()));
        }
        addPlayers(a.accessToken(), auctionId, players);
        return new Setup(a, auctionId, owners, teams);
    }

    private static Map<String, Object> getBody(String token, String auctionId) {
        Response response = get(token, auctionId);
        response.then().statusCode(200);
        return body(response);
    }

    private static void assertReadiness(String token, String auctionId, Map<String, Object> expected) {
        assertThat(getBody(token, auctionId).get("startReadiness")).isEqualTo(expected);
    }

    private static void assertActionItems(Setup s, List<Map<String, Object>> expected) {
        Map<String, Object> viewed = getBody(s.token(), s.auctionId());
        assertThat(viewed).containsKey("actionItems");
        assertThat(viewed.get("actionItems")).isEqualTo(expected);
    }

    // ------------------------------------------------------------------ AC-11

    @Test
    @Tag("AC-11")
    void readinessIsPublicAndTurnsEligibleOnceEnoughPlayers() {
        Setup s = setup(4, 5, 3, 12);
        s.acceptAll();

        assertReadiness(null, s.auctionId(), readiness(3, 12, 14, 3, 0, 0, false));
        addPlayers(s.token(), s.auctionId(), 2);
        assertReadiness(null, s.auctionId(), readiness(3, 14, 14, 3, 0, 0, true));
        // Same for the auctioneer, an owner and another user
        TestUser b = registerUserAccount("Bala", "Murthy");
        for (String token : List.of(s.token(), s.owners().get(0).accessToken(), b.accessToken())) {
            assertReadiness(token, s.auctionId(), readiness(3, 14, 14, 3, 0, 0, true));
        }
    }

    // ------------------------------------------------------------------ AC-12

    @Test
    @Tag("AC-12")
    void fewerThanTwoTeamsNeedMaxPlusMin() {
        Setup none = setup(4, 5, 0, 0);
        assertReadiness(null, none.auctionId(), readiness(0, 0, 9, 0, 0, 0, false));

        Setup one = setup(4, 5, 1, 0);
        one.acceptAll();
        assertReadiness(null, one.auctionId(), readiness(1, 0, 9, 1, 0, 0, false));
        // Even with 9 players, one team is never eligible
        addPlayers(one.token(), one.auctionId(), 9);
        assertReadiness(null, one.auctionId(), readiness(1, 9, 9, 1, 0, 0, false));
    }

    // ------------------------------------------------------------------ AC-13

    @Test
    @Tag("AC-13")
    void pendingAndDeclinedOwnersBlockReadiness() {
        Setup s = setup(4, 5, 2, 9);
        assertReadiness(null, s.auctionId(), readiness(2, 9, 9, 0, 2, 0, false));

        accept(s.owners().get(0).accessToken(), s.auctionId(), s.teams().get(0)).then().statusCode(200);
        reject(s.owners().get(1).accessToken(), s.auctionId(), s.teams().get(1)).then().statusCode(200);
        assertReadiness(null, s.auctionId(), readiness(2, 9, 9, 1, 0, 1, false));

        accept(s.owners().get(1).accessToken(), s.auctionId(), s.teams().get(1)).then().statusCode(200);
        assertReadiness(null, s.auctionId(), readiness(2, 9, 9, 2, 0, 0, true));
    }

    // ------------------------------------------------------------------ AC-14

    @Test
    @Tag("AC-14")
    void actionItemsForOnePendingTeamAndNoPlayers() {
        Setup s = setup(4, 5, 1, 0);
        assertActionItems(s, List.of(
                actionItem("ADD_TEAMS", 1, "Add 1 more team(s)"),
                actionItem("OWNERS_PENDING", 1, "1 team owner(s) haven't accepted yet")));
    }

    @Test
    @Tag("AC-14")
    void actionItemsForMixedOwnersAndTooFewPlayersThenEmptyWhenReady() {
        Setup s = setup(4, 5, 3, 12);
        reject(s.owners().get(1).accessToken(), s.auctionId(), s.teams().get(1)).then().statusCode(200);
        accept(s.owners().get(2).accessToken(), s.auctionId(), s.teams().get(2)).then().statusCode(200);

        assertReadiness(s.token(), s.auctionId(), readiness(3, 12, 14, 1, 1, 1, false));
        assertActionItems(s, List.of(
                actionItem("OWNERS_PENDING", 1, "1 team owner(s) haven't accepted yet"),
                actionItem("OWNERS_REJECTED", 1, "1 team owner(s) declined: change the owner or remove the team"),
                actionItem("ADD_PLAYERS", 2, "Add 2 more players or reduce min players per team to 2")));

        s.acceptAll();
        addPlayers(s.token(), s.auctionId(), 2);
        assertActionItems(s, List.of());
        assertReadiness(s.token(), s.auctionId(), readiness(3, 14, 14, 3, 0, 0, true));
    }

    @Test
    @Tag("EDGE")
    void noTeamsAsksForTwoTeams() {
        Setup s = setup(4, 5, 0, 3);
        assertActionItems(s, List.of(actionItem("ADD_TEAMS", 2, "Add 2 more team(s)")));
    }

    @Test
    @Tag("EDGE")
    void addPlayersSuggestsReducingMax() {
        // T = 3, M = 5, m = 2, P = 8: R = 12, X = 4; Y = 8 - 10 < 1; Z = (8 - 2) / 2 = 3 >= 2
        Setup s = setup(2, 5, 3, 8);
        s.acceptAll();
        assertActionItems(s, List.of(
                actionItem("ADD_PLAYERS", 4, "Add 4 more players or reduce max players per team to 3")));
    }

    @Test
    @Tag("EDGE")
    void addPlayersSuggestsSettingMinAndMax() {
        // T = 4, M = 5, m = 4, P = 10: R = 19, X = 9; Y < 1; Z = (10 - 4) / 3 = 2 < 4; W = 10 / 4 = 2
        Setup s = setup(4, 5, 4, 10);
        s.acceptAll();
        assertActionItems(s, List.of(
                actionItem("ADD_PLAYERS", 9, "Add 9 more players or set min and max players per team to 2")));
    }

    @Test
    @Tag("EDGE")
    void addPlayersWithoutSuggestionWhenNoneApplies() {
        // T = 3, M = 5, m = 2, P = 2: R = 12, X = 10; Y < 1; Z = 0 < 2; W = 0
        Setup s = setup(2, 5, 3, 2);
        s.acceptAll();
        assertActionItems(s, List.of(actionItem("ADD_PLAYERS", 10, "Add 10 more players")));
    }

    @Test
    @Tag("EDGE")
    void twoTeamBoundaryOneShortThenExactlyEnough() {
        // T = 2, M = 5, m = 3: R = 8; P = 7 -> X = 1, Y = 7 - 5 = 2
        Setup s = setup(3, 5, 2, 7);
        s.acceptAll();
        assertReadiness(null, s.auctionId(), readiness(2, 7, 8, 2, 0, 0, false));
        assertActionItems(s, List.of(
                actionItem("ADD_PLAYERS", 1, "Add 1 more players or reduce min players per team to 2")));
        addPlayers(s.token(), s.auctionId(), 1);
        assertReadiness(null, s.auctionId(), readiness(2, 8, 8, 2, 0, 0, true));
        assertActionItems(s, List.of());
    }

    @Test
    @Tag("EDGE")
    void ownerChangeMovesDeclinedToPendingAndRemovalsUpdateCounts() {
        Setup s = setup(4, 5, 3, 14);
        accept(s.owners().get(0).accessToken(), s.auctionId(), s.teams().get(0)).then().statusCode(200);
        reject(s.owners().get(1).accessToken(), s.auctionId(), s.teams().get(1)).then().statusCode(200);
        assertReadiness(null, s.auctionId(), readiness(3, 14, 14, 1, 1, 1, false));

        TestUser newOwner = registerUserAccount("Naveen", "Kumar");
        putTeam(s.token(), s.auctionId(), s.teams().get(1), editTeamBody("Team Suresh", newOwner.phone(), 1))
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("PENDING"));
        assertReadiness(null, s.auctionId(), readiness(3, 14, 14, 1, 2, 0, false));

        // Remove the pending third team: T = 2, R = 9
        deleteTeam(s.token(), s.auctionId(), s.teams().get(2)).then().statusCode(204);
        assertReadiness(null, s.auctionId(), readiness(2, 14, 9, 1, 1, 0, false));
        accept(newOwner.accessToken(), s.auctionId(), s.teams().get(1)).then().statusCode(200);
        assertReadiness(null, s.auctionId(), readiness(2, 14, 9, 2, 0, 0, true));
        assertActionItems(s, List.of());
    }

    @Test
    @Tag("EDGE")
    void playerRemovalAndAuctionEditRecomputeReadiness() {
        Setup s = setup(4, 5, 2, 8);
        s.acceptAll();
        long extra = createPlayerId(s.token(), s.auctionId(), minimalPlayerBody("Extra", "BOWLER"));
        assertReadiness(null, s.auctionId(), readiness(2, 9, 9, 2, 0, 0, true));

        deletePlayer(s.token(), s.auctionId(), extra).then().statusCode(204);
        assertReadiness(null, s.auctionId(), readiness(2, 8, 9, 2, 0, 0, false));

        // Edit m = 3, M = 5: R = 8, eligible; the PUT response carries neither field
        Response edited = putAuction(s.token(), s.auctionId(), editBody(auctionBody(3, 5, 1), 0));
        edited.then().statusCode(200);
        assertThat(body(edited)).doesNotContainKey("startReadiness").doesNotContainKey("actionItems");
        assertReadiness(null, s.auctionId(), readiness(2, 8, 8, 2, 0, 0, true));
    }

    @Test
    @Tag("EDGE")
    void createResponseCarriesNeitherField() {
        TestUser a = registerUserAccount("Asha", "Rao");
        Response created = postAuction(a.accessToken(), auctionBody(4, 5, 1));
        created.then().statusCode(201);
        assertThat(body(created)).doesNotContainKey("startReadiness").doesNotContainKey("actionItems");
        // The GET right after carries both for the auctioneer
        Map<String, Object> viewed = getBody(a.accessToken(), created.path("id"));
        assertThat(viewed.get("startReadiness")).isEqualTo(readiness(0, 0, 9, 0, 0, 0, false));
        assertThat(viewed.get("actionItems")).isEqualTo(List.of(actionItem("ADD_TEAMS", 2, "Add 2 more team(s)")));
    }

    @Test
    @Tag("EDGE")
    void invalidTokenOnTheAuctionGetReturns401() {
        Setup s = setup(4, 5, 0, 0);
        given().header("Authorization", "Bearer abc.def.ghi")
                .get(AuctionTestHelper.AUCTIONS + "/" + s.auctionId())
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-15

    @Test
    @Tag("AC-15")
    void actionItemsOnlyForTheAuctioneer() {
        Setup s = setup(4, 5, 3, 12);
        reject(s.owners().get(1).accessToken(), s.auctionId(), s.teams().get(1)).then().statusCode(200);
        accept(s.owners().get(2).accessToken(), s.auctionId(), s.teams().get(2)).then().statusCode(200);
        TestUser b = registerUserAccount("Bala", "Murthy");

        List<String> callers = new ArrayList<>();
        callers.add(s.owners().get(0).accessToken());
        callers.add(b.accessToken());
        callers.add(null);
        for (String token : callers) {
            Map<String, Object> viewed = getBody(token, s.auctionId());
            assertThat(viewed).doesNotContainKey("actionItems");
            assertThat(viewed.get("startReadiness")).isEqualTo(readiness(3, 12, 14, 1, 1, 1, false));
        }
    }

    // ------------------------------------------------------------------ AC-16

    @Test
    @Tag("AC-16")
    void auctioneersListItemsCarryTheSameActionItemsAsTheirGet() {
        Setup mixed = setup(4, 5, 3, 12);
        reject(mixed.owners().get(1).accessToken(), mixed.auctionId(), mixed.teams().get(1)).then().statusCode(200);
        accept(mixed.owners().get(2).accessToken(), mixed.auctionId(), mixed.teams().get(2)).then().statusCode(200);
        String empty = createAuction(mixed.a(), 4, 5, 2);

        for (Map<String, ?> query : List.of(Map.<String, Object>of(), Map.<String, Object>of("role", "AUCTIONEER"))) {
            Response listed = list(mixed.token(), query);
            listed.then().statusCode(200);
            for (String id : List.of(mixed.auctionId(), empty)) {
                Map<String, Object> item = findItem(listed, id);
                assertThat(item).as("item %s", id).isNotNull().doesNotContainKey("startReadiness");
                assertThat(item.get("actionItems")).isEqualTo(getBody(mixed.token(), id).get("actionItems"));
            }
            assertThat(findItem(listed, empty).get("actionItems"))
                    .isEqualTo(List.of(actionItem("ADD_TEAMS", 2, "Add 2 more team(s)")));
        }

        Response ownerList = list(mixed.owners().get(0).accessToken());
        ownerList.then().statusCode(200);
        Map<String, Object> ownerItem = findItem(ownerList, mixed.auctionId());
        assertThat(ownerItem).isNotNull().doesNotContainKey("actionItems").doesNotContainKey("startReadiness");
    }
}
