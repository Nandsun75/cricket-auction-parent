package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.assertStoredLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.createTeam;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.extractId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static com.cricketauction.functional.TeamTestHelper.teamPath;
import static com.cricketauction.functional.TeamTestHelper.teamsPath;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-006 (Team purse): black-box functional tests covering AC-1..AC-4, BR-2, BR-4 and edge cases.
 * <p>
 * Verifies that team reads and writes omit {@code purse} in DRAFT, team reads expose exact {@code purse}
 * {@code { budget, spent, remaining, squadSize, maxPlayers }} (without {@code maxBid}/{@code canBid}) in LIVE
 * and COMPLETED for public and authenticated callers while preserving {@code phoneMasked} visibility and
 * {@code logoUrl}, reflect custom/edited auction settings and 1B-point boundary budgets, and remain unchanged
 * when LIVE/COMPLETED team writes are rejected.
 */
@Tag("FEAT-006")
class FEAT006TeamPurseFT extends FunctionalTestBase {

    private static final long DEFAULT_BUDGET = 100_000L;
    private static final int DEFAULT_MIN_PLAYERS = 2;
    private static final int DEFAULT_MAX_PLAYERS = 3;
    private static final int DEFAULT_PLAYERS_FOR_TWO_TEAMS = 6;
    private static final long MAX_BUDGET_BOUNDARY = 1_000_000_000L;

    private static final List<String> EXPECTED_PURSE_KEYS =
            List.of("budget", "spent", "remaining", "squadSize", "maxPlayers");

    // ------------------------------------------------------------------ fixtures

    /** Creates the story's DRAFT fixture: budget 100,000, minBid 1,000, min 2, max 3, 2 accepted teams, 6 players. */
    private static Setup draftFixture(TestUser auctioneer) {
        Map<String, Object> body = auctionBody(DEFAULT_MIN_PLAYERS, DEFAULT_MAX_PLAYERS, 1);
        body.put("budgetPerTeam", DEFAULT_BUDGET);
        body.put("minBid", 1_000L);
        String auctionId = createAuctionId(auctioneer.accessToken(), body);
        return fill(auctioneer, auctionId, 2, DEFAULT_PLAYERS_FOR_TWO_TEAMS);
    }

    /** Creates and starts the story's LIVE fixture (200 LIVE). */
    private static Setup liveFixture() {
        Setup s = draftFixture(freshAuctioneer());
        start(s.token(), s.auctionId()).then().statusCode(200);
        return s;
    }

    /** Creates, starts and completes the story's COMPLETED fixture (200 COMPLETED). */
    private static Setup completedFixture() {
        Setup s = liveFixture();
        complete(s.token(), s.auctionId()).then().statusCode(200);
        return s;
    }

    // ------------------------------------------------------------------ assertions

    private static void assertNoPurseKey(Map<String, Object> team) {
        assertThat(team).doesNotContainKeys("purse", "maxBid", "canBid");
    }

    @SuppressWarnings("unchecked")
    private static void assertPurse(
            Map<String, Object> team, long budget, long spent, long remaining, int squadSize, int maxPlayers) {
        assertThat(team).containsKey("purse");
        assertThat(team).doesNotContainKeys("maxBid", "canBid");
        Object rawPurse = team.get("purse");
        assertThat(rawPurse).isInstanceOf(Map.class);
        Map<String, Object> purse = (Map<String, Object>) rawPurse;
        assertThat(purse).containsOnlyKeys(EXPECTED_PURSE_KEYS);
        assertThat(((Number) purse.get("budget")).longValue()).isEqualTo(budget);
        assertThat(((Number) purse.get("spent")).longValue()).isEqualTo(spent);
        assertThat(((Number) purse.get("remaining")).longValue()).isEqualTo(remaining);
        assertThat(((Number) purse.get("squadSize")).intValue()).isEqualTo(squadSize);
        assertThat(((Number) purse.get("maxPlayers")).intValue()).isEqualTo(maxPlayers);
    }

    private static void assertInitialPurse(Map<String, Object> team, long budget, int maxPlayers) {
        assertPurse(team, budget, 0L, budget, 0, maxPlayers);
    }

    @SuppressWarnings("unchecked")
    private static void assertTeamContractFields(Map<String, Object> team, String auctionId, long expectedTeamId) {
        assertThat(((Number) team.get("id")).longValue()).isEqualTo(expectedTeamId);
        assertThat(team.get("auctionId")).isEqualTo(auctionId);
        assertThat(team.get("name")).isInstanceOf(String.class);
        assertThat(team).containsKey("logoUrl");
        assertThat(team.get("version")).isInstanceOf(Number.class);
        assertThat((String) team.get("createdAt")).endsWith("Z");
        assertThat((String) team.get("updatedAt")).endsWith("Z");
        Map<String, Object> owner = (Map<String, Object>) team.get("owner");
        assertThat(owner).isNotNull();
        assertThat(owner.get("name")).isInstanceOf(String.class);
        assertThat(owner.get("status")).isEqualTo("ACCEPTED");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ownerOf(Map<String, Object> team) {
        return (Map<String, Object>) team.get("owner");
    }

    private static void assertNoFullPhone(Response response, TestUser... users) {
        String raw = response.asString();
        for (TestUser user : users) {
            assertThat(raw).doesNotContain(user.phone());
        }
    }

    // ------------------------------------------------------------------ AC-1: no purse in DRAFT

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void draftTeamReadsHaveNoPurseKeyForAnyCaller() {
        TestUser a = freshAuctioneer();
        TestUser b = registerUserAccount("Bala", "Nair");

        // Empty DRAFT auction returns []
        String emptyAuctionId = createAuctionId(a.accessToken(), auctionBody(DEFAULT_MIN_PLAYERS, DEFAULT_MAX_PLAYERS, 1));
        listTeams(emptyAuctionId).then().statusCode(200).body("$", empty());

        // Populated DRAFT auction with accepted owners and players
        Setup s = draftFixture(a);
        long t1 = s.team(0);
        long t2 = s.team(1);
        TestUser o1 = s.owner(0);
        TestUser o2 = s.owner(1);

        // Verify list & get for owner A, team owner O1, team owner O2, other user B, and anonymous caller
        List<String> tokens = java.util.Arrays.asList(a.accessToken(), o1.accessToken(), o2.accessToken(), b.accessToken(), null);
        for (String token : tokens) {
            Response listed = token == null ? listTeams(s.auctionId()) : listTeams(token, s.auctionId());
            listed.then().statusCode(200);
            assertThat(listed.asString()).doesNotContain("\"purse\"");
            List<Map<String, Object>> items = listed.path("$");
            assertThat(items).hasSize(2);
            items.forEach(FEAT006TeamPurseFT::assertNoPurseKey);

            Response fetchedT1 = token == null ? getTeam(s.auctionId(), t1) : getTeam(token, s.auctionId(), t1);
            fetchedT1.then().statusCode(200);
            assertThat(fetchedT1.asString()).doesNotContain("\"purse\"");
            assertNoPurseKey(fetchedT1.path("$"));

            Response fetchedT2 = token == null ? getTeam(s.auctionId(), t2) : getTeam(token, s.auctionId(), t2);
            fetchedT2.then().statusCode(200);
            assertThat(fetchedT2.asString()).doesNotContain("\"purse\"");
            assertNoPurseKey(fetchedT2.path("$"));
        }
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void draftTeamWriteAndInvitationResponsesHaveNoPurseKey() {
        TestUser a = freshAuctioneer();
        TestUser o1 = freshOwner();
        TestUser o2 = freshOwner();
        String auctionId = createAuctionId(a.accessToken(), auctionBody(DEFAULT_MIN_PLAYERS, DEFAULT_MAX_PLAYERS, 1));

        // POST .../teams
        Response createdT1 = createTeam(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        assertThat(createdT1.asString()).doesNotContain("\"purse\"");
        assertNoPurseKey(createdT1.path("$"));
        long t1 = extractId(createdT1);

        Response createdT2 = createTeam(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());
        assertThat(createdT2.asString()).doesNotContain("\"purse\"");
        assertNoPurseKey(createdT2.path("$"));
        long t2 = extractId(createdT2);

        // PUT .../teams/{T1}
        Response edited = putTeam(a.accessToken(), auctionId, t1, editTeamBody("Deccan Hawks", o1.phone(), 0));
        edited.then().statusCode(200);
        assertThat(edited.asString()).doesNotContain("\"purse\"");
        assertNoPurseKey(edited.path("$"));

        // PUT .../teams/{T1}/logo
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        Response uploadedLogo = putLogo(a.accessToken(), auctionId, t1, logo, "hawks.png", "image/png");
        uploadedLogo.then().statusCode(200);
        assertThat(uploadedLogo.asString()).doesNotContain("\"purse\"");
        assertNoPurseKey(uploadedLogo.path("$"));

        // POST .../teams/{T1}/accept and POST .../teams/{T2}/reject
        Response accepted = accept(o1.accessToken(), auctionId, t1);
        accepted.then().statusCode(200);
        assertThat(accepted.asString()).doesNotContain("\"purse\"");
        assertNoPurseKey(accepted.path("$"));

        Response rejected = reject(o2.accessToken(), auctionId, t2);
        rejected.then().statusCode(200);
        assertThat(rejected.asString()).doesNotContain("\"purse\"");
        assertNoPurseKey(rejected.path("$"));
    }

    // ------------------------------------------------------------------ AC-2: purse when LIVE

    @Test
    @Tag("AC-2")
    @Tag("BR-2")
    void liveAuctionReturnsPurseForAnonymousCallerOnListAndGet() {
        Setup s = liveFixture();
        long t1 = s.team(0);
        long t2 = s.team(1);

        // Public GET .../teams without token
        Response listed = given().header("X-Request-Id", "ft-feat006-live-list-1").get(teamsPath(s.auctionId()));
        listed.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat006-live-list-1"));
        assertNoFullPhone(listed, s.owner(0), s.owner(1));

        List<Map<String, Object>> teams = listed.path("$");
        assertThat(teams).hasSize(2);
        assertTeamContractFields(teams.get(0), s.auctionId(), t1);
        assertInitialPurse(teams.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teams.get(0))).doesNotContainKey("phoneMasked");

        assertTeamContractFields(teams.get(1), s.auctionId(), t2);
        assertInitialPurse(teams.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teams.get(1))).doesNotContainKey("phoneMasked");

        // Public GET .../teams/{T1} and {T2} without token
        Response fetchedT1 = given().header("X-Request-Id", "ft-feat006-live-get-1").get(teamPath(s.auctionId(), t1));
        fetchedT1.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat006-live-get-1"));
        assertNoFullPhone(fetchedT1, s.owner(0), s.owner(1));
        Map<String, Object> t1Body = fetchedT1.path("$");
        assertTeamContractFields(t1Body, s.auctionId(), t1);
        assertInitialPurse(t1Body, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(t1Body)).doesNotContainKey("phoneMasked");
        assertThat(t1Body).isEqualTo(teams.get(0));

        Response fetchedT2 = getTeam(s.auctionId(), t2);
        fetchedT2.then().statusCode(200);
        assertNoFullPhone(fetchedT2, s.owner(0), s.owner(1));
        Map<String, Object> t2Body = fetchedT2.path("$");
        assertTeamContractFields(t2Body, s.auctionId(), t2);
        assertInitialPurse(t2Body, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(t2Body)).doesNotContainKey("phoneMasked");
        assertThat(t2Body).isEqualTo(teams.get(1));
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-2")
    void liveAuctionReturnsPurseForAllAuthenticatedCallersAndPreservesPhoneVisibilityAndLogo() {
        TestUser a = freshAuctioneer();
        TestUser b = registerUserAccount("Bala", "Iyer");
        Setup s = draftFixture(a);
        long t1 = s.team(0);
        long t2 = s.team(1);
        TestUser o1 = s.owner(0);
        TestUser o2 = s.owner(1);

        // Give T1 a PNG logo before starting; leave T2 without one
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), s.auctionId(), t1, logo, "t1.png", "image/png").then().statusCode(200);
        String expectedLogoUrl = "/api/v1/auctions/" + s.auctionId() + "/teams/" + t1 + "/logo";

        start(a.accessToken(), s.auctionId()).then().statusCode(200);

        // 1. Auctioneer A sees purse + phoneMasked on BOTH teams
        Response listAsA = listTeams(a.accessToken(), s.auctionId());
        listAsA.then().statusCode(200);
        assertNoFullPhone(listAsA, o1, o2);
        List<Map<String, Object>> teamsA = listAsA.path("$");
        assertThat(teamsA).hasSize(2);
        assertInitialPurse(teamsA.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(teamsA.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teamsA.get(0)).get("phoneMasked")).isEqualTo(o1.phoneMasked());
        assertThat(ownerOf(teamsA.get(1)).get("phoneMasked")).isEqualTo(o2.phoneMasked());
        assertThat(teamsA.get(0).get("logoUrl")).isEqualTo(expectedLogoUrl);
        assertThat(teamsA.get(1).get("logoUrl")).isNull();

        Response getT1AsA = getTeam(a.accessToken(), s.auctionId(), t1);
        getT1AsA.then().statusCode(200);
        assertInitialPurse(getT1AsA.path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(getT1AsA.path("$")).get("phoneMasked")).isEqualTo(o1.phoneMasked());
        assertThat((String) getT1AsA.path("logoUrl")).isEqualTo(expectedLogoUrl);
        assertStoredLogo(s.auctionId(), t1, "image/png", logo);

        // 2. Team owner O1 sees purse on both, phoneMasked on T1 ONLY
        Response listAsO1 = listTeams(o1.accessToken(), s.auctionId());
        listAsO1.then().statusCode(200);
        assertNoFullPhone(listAsO1, o1, o2);
        List<Map<String, Object>> teamsO1 = listAsO1.path("$");
        assertInitialPurse(teamsO1.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(teamsO1.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teamsO1.get(0)).get("phoneMasked")).isEqualTo(o1.phoneMasked());
        assertThat(ownerOf(teamsO1.get(1))).doesNotContainKey("phoneMasked");

        Response getT1AsO1 = getTeam(o1.accessToken(), s.auctionId(), t1);
        getT1AsO1.then().statusCode(200);
        assertInitialPurse(getT1AsO1.path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(getT1AsO1.path("$")).get("phoneMasked")).isEqualTo(o1.phoneMasked());

        Response getT2AsO1 = getTeam(o1.accessToken(), s.auctionId(), t2);
        getT2AsO1.then().statusCode(200);
        assertInitialPurse(getT2AsO1.path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(getT2AsO1.path("$"))).doesNotContainKey("phoneMasked");

        // 3. Team owner O2 sees purse on both, phoneMasked on T2 ONLY
        Response listAsO2 = listTeams(o2.accessToken(), s.auctionId());
        listAsO2.then().statusCode(200);
        assertNoFullPhone(listAsO2, o1, o2);
        List<Map<String, Object>> teamsO2 = listAsO2.path("$");
        assertInitialPurse(teamsO2.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(teamsO2.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teamsO2.get(0))).doesNotContainKey("phoneMasked");
        assertThat(ownerOf(teamsO2.get(1)).get("phoneMasked")).isEqualTo(o2.phoneMasked());

        // 4. Unrelated authenticated user B sees purse on both, NO phoneMasked on either
        Response listAsB = listTeams(b.accessToken(), s.auctionId());
        listAsB.then().statusCode(200);
        assertNoFullPhone(listAsB, o1, o2);
        List<Map<String, Object>> teamsB = listAsB.path("$");
        assertInitialPurse(teamsB.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(teamsB.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teamsB.get(0))).doesNotContainKey("phoneMasked");
        assertThat(ownerOf(teamsB.get(1))).doesNotContainKey("phoneMasked");

        Response getT1AsB = getTeam(b.accessToken(), s.auctionId(), t1);
        getT1AsB.then().statusCode(200);
        assertInitialPurse(getT1AsB.path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(getT1AsB.path("$"))).doesNotContainKey("phoneMasked");
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-2")
    @Tag("EDGE")
    void livePurseReflectsDifferentAuctionBudgetsMaxPlayersBoundaryAndDraftEdits() {
        // Auction 1: max 1,000,000,000-point budget boundary (long/bigint) and maxPlayersPerTeam = 4
        TestUser a1 = freshAuctioneer();
        Map<String, Object> body1 = auctionBody(2, 4, 1);
        body1.put("budgetPerTeam", MAX_BUDGET_BOUNDARY);
        String auction1 = createAuctionId(a1.accessToken(), body1);
        Setup s1 = fill(a1, auction1, 2, 8);
        start(a1.accessToken(), auction1).then().statusCode(200);

        // Auction 2: created with budget 100,000 and max 3, teams added, then edited in DRAFT to 500,000 and max 5
        TestUser a2 = freshAuctioneer();
        Map<String, Object> body2 = auctionBody(2, 3, 1);
        body2.put("budgetPerTeam", 100_000L);
        String auction2 = createAuctionId(a2.accessToken(), body2);
        Setup s2 = fill(a2, auction2, 3, 0);

        Map<String, Object> editedBody2 = new LinkedHashMap<>(body2);
        editedBody2.put("budgetPerTeam", 500_000L);
        editedBody2.put("minPlayersPerTeam", 2);
        editedBody2.put("maxPlayersPerTeam", 5);
        long v2 = auctionVersion(auction2);
        putAuction(a2.accessToken(), auction2, editBody(editedBody2, v2)).then().statusCode(200);

        // Still DRAFT after edit -> still no purse key
        Response draftRead2 = getTeam(auction2, s2.team(0));
        draftRead2.then().statusCode(200);
        assertNoPurseKey(draftRead2.path("$"));

        addPlayers(a2.accessToken(), auction2, 15);
        start(a2.accessToken(), auction2).then().statusCode(200);

        // Auction 1 reflects 1,000,000,000 budget and maxPlayers 4
        List<Map<String, Object>> teams1 = listTeams(auction1).then().statusCode(200).extract().path("$");
        assertThat(teams1).hasSize(2);
        teams1.forEach(team -> assertInitialPurse(team, MAX_BUDGET_BOUNDARY, 4));
        assertInitialPurse(getTeam(auction1, s1.team(0)).then().statusCode(200).extract().path("$"), MAX_BUDGET_BOUNDARY, 4);

        // Auction 2 reflects edited 500,000 budget and maxPlayers 5 across all 3 teams in creation order
        List<Map<String, Object>> teams2 = listTeams(auction2).then().statusCode(200).extract().path("$");
        assertThat(teams2).hasSize(3);
        assertThat(teams2.stream().map(t -> ((Number) t.get("id")).longValue()).toList())
                .containsExactly(s2.team(0), s2.team(1), s2.team(2));
        teams2.forEach(team -> assertInitialPurse(team, 500_000L, 5));
        assertInitialPurse(getTeam(auction2, s2.team(2)).then().statusCode(200).extract().path("$"), 500_000L, 5);
    }

    // ------------------------------------------------------------------ AC-3: purse when COMPLETED

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void completedAuctionRetainsPurseAcrossLifecycleForAnonymousAndAuthenticatedCallers() {
        TestUser a = freshAuctioneer();
        TestUser b = registerUserAccount("Bala", "Iyer");
        Setup s = draftFixture(a);
        long t1 = s.team(0);
        long t2 = s.team(1);
        TestUser o1 = s.owner(0);
        TestUser o2 = s.owner(1);

        // Upload logo on T1 in DRAFT and verify no purse key in DRAFT
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), s.auctionId(), t1, logo, "t1.png", "image/png").then().statusCode(200);
        assertNoPurseKey(getTeam(s.auctionId(), t1).then().statusCode(200).extract().path("$"));

        // DRAFT -> LIVE: capture exact LIVE public & owner views
        start(a.accessToken(), s.auctionId()).then().statusCode(200);
        List<Map<String, Object>> livePublicList =
                listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        Map<String, Object> livePublicT1 =
                getTeam(s.auctionId(), t1).then().statusCode(200).extract().path("$");
        assertInitialPurse(livePublicList.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(livePublicList.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);

        // LIVE -> COMPLETED
        complete(a.accessToken(), s.auctionId()).then().statusCode(200);

        // Public reads in COMPLETED still return exact same purse and team fields
        Response completedPublicListRes =
                given().header("X-Request-Id", "ft-feat006-comp-list-1").get(teamsPath(s.auctionId()));
        completedPublicListRes.then().statusCode(200).header("X-Request-Id", equalTo("ft-feat006-comp-list-1"));
        assertNoFullPhone(completedPublicListRes, o1, o2);
        List<Map<String, Object>> completedPublicList = completedPublicListRes.path("$");
        assertThat(completedPublicList).isEqualTo(livePublicList);
        completedPublicList.forEach(team -> assertInitialPurse(team, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS));

        Response completedPublicT1Res = getTeam(s.auctionId(), t1);
        completedPublicT1Res.then().statusCode(200);
        assertNoFullPhone(completedPublicT1Res, o1, o2);
        Map<String, Object> completedPublicT1 = completedPublicT1Res.path("$");
        assertThat(completedPublicT1).isEqualTo(livePublicT1);
        assertInitialPurse(completedPublicT1, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(completedPublicT1)).doesNotContainKey("phoneMasked");

        Response completedPublicT2Res = getTeam(s.auctionId(), t2);
        completedPublicT2Res.then().statusCode(200);
        assertInitialPurse(completedPublicT2Res.path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);

        // Authenticated reads in COMPLETED retain purse + phoneMasked visibility rules
        Response completedAsA = listTeams(a.accessToken(), s.auctionId());
        completedAsA.then().statusCode(200);
        assertNoFullPhone(completedAsA, o1, o2);
        List<Map<String, Object>> teamsA = completedAsA.path("$");
        assertInitialPurse(teamsA.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(teamsA.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teamsA.get(0)).get("phoneMasked")).isEqualTo(o1.phoneMasked());
        assertThat(ownerOf(teamsA.get(1)).get("phoneMasked")).isEqualTo(o2.phoneMasked());

        Response completedAsO1 = listTeams(o1.accessToken(), s.auctionId());
        completedAsO1.then().statusCode(200);
        List<Map<String, Object>> teamsO1 = completedAsO1.path("$");
        assertInitialPurse(teamsO1.get(0), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(teamsO1.get(1), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(teamsO1.get(0)).get("phoneMasked")).isEqualTo(o1.phoneMasked());
        assertThat(ownerOf(teamsO1.get(1))).doesNotContainKey("phoneMasked");

        Response completedAsB = getTeam(b.accessToken(), s.auctionId(), t1);
        completedAsB.then().statusCode(200);
        assertInitialPurse(completedAsB.path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertThat(ownerOf(completedAsB.path("$"))).doesNotContainKey("phoneMasked");

        // Boundary check: 1,000,000,000 budget survives LIVE -> COMPLETED intact
        TestUser aBig = freshAuctioneer();
        Map<String, Object> bigBody = auctionBody(2, 4, 1);
        bigBody.put("budgetPerTeam", MAX_BUDGET_BOUNDARY);
        String bigAuction = createAuctionId(aBig.accessToken(), bigBody);
        Setup sBig = fill(aBig, bigAuction, 2, 8);
        start(aBig.accessToken(), bigAuction).then().statusCode(200);
        complete(aBig.accessToken(), bigAuction).then().statusCode(200);

        List<Map<String, Object>> bigTeams = listTeams(bigAuction).then().statusCode(200).extract().path("$");
        assertThat(bigTeams).hasSize(2);
        bigTeams.forEach(team -> assertInitialPurse(team, MAX_BUDGET_BOUNDARY, 4));
        assertInitialPurse(getTeam(bigAuction, sBig.team(0)).then().statusCode(200).extract().path("$"), MAX_BUDGET_BOUNDARY, 4);
    }

    // ------------------------------------------------------------------ AC-4: team writes locked, purse unchanged

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void liveTeamWritesReturnAuctionLockedAndLeavePurseUnchanged() {
        TestUser a = freshAuctioneer();
        Setup s = draftFixture(a);
        long t1 = s.team(0);
        long t2 = s.team(1);
        TestUser o1 = s.owner(0);

        // Give T1 a logo while DRAFT so we can verify replace-logo and add-logo are both locked
        byte[] origLogo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), s.auctionId(), t1, origLogo, "t1.png", "image/png").then().statusCode(200);

        start(a.accessToken(), s.auctionId()).then().statusCode(200);

        List<Map<String, Object>> beforeAsA = listTeams(a.accessToken(), s.auctionId()).then().statusCode(200).extract().path("$");
        List<Map<String, Object>> beforeAnon = listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        Map<String, Object> t1Before = getTeam(a.accessToken(), s.auctionId(), t1).then().statusCode(200).extract().path("$");
        String t1Name = (String) t1Before.get("name");
        long t1Version = ((Number) t1Before.get("version")).longValue();
        byte[] replacementLogo = validPngOfExactSize(SAMPLE_PNG_BYTES + 16);

        // All team mutations by auctioneer A -> 409 AUCTION_LOCKED
        assertProblem(postTeam(a.accessToken(), s.auctionId(), teamBody("Late Strikers", freshOwner().phone())), 409, "AUCTION_LOCKED");
        assertProblem(
                putTeam(a.accessToken(), s.auctionId(), t1, editTeamBody("Renamed " + t1Name, o1.phone(), t1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(
                putTeam(a.accessToken(), s.auctionId(), t1, editTeamBody(t1Name, freshOwner().phone(), t1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(deleteTeam(a.accessToken(), s.auctionId(), t2), 409, "AUCTION_LOCKED");
        assertProblem(putLogo(a.accessToken(), s.auctionId(), t1, replacementLogo, "new1.png", "image/png"), 409, "AUCTION_LOCKED");
        assertProblem(putLogo(a.accessToken(), s.auctionId(), t2, replacementLogo, "new2.png", "image/png"), 409, "AUCTION_LOCKED");

        // Owner accept / reject -> 409 AUCTION_LOCKED
        assertProblem(accept(o1.accessToken(), s.auctionId(), t1), 409, "AUCTION_LOCKED");
        assertProblem(reject(o1.accessToken(), s.auctionId(), t1), 409, "AUCTION_LOCKED");

        // Teams and purse values are completely unchanged afterwards
        List<Map<String, Object>> afterAsA = listTeams(a.accessToken(), s.auctionId()).then().statusCode(200).extract().path("$");
        List<Map<String, Object>> afterAnon = listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        assertThat(afterAsA).isEqualTo(beforeAsA);
        assertThat(afterAnon).isEqualTo(beforeAnon);
        afterAnon.forEach(team -> assertInitialPurse(team, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS));
        assertInitialPurse(getTeam(s.auctionId(), t1).then().statusCode(200).extract().path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertInitialPurse(getTeam(s.auctionId(), t2).then().statusCode(200).extract().path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
        assertStoredLogo(s.auctionId(), t1, "image/png", origLogo);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void liveTeamWritesByNonOwnerAndTeamOwnerReturnForbiddenAndLeavePurseUnchanged() {
        Setup s = liveFixture();
        long t1 = s.team(0);
        TestUser o1 = s.owner(0);
        TestUser b = registerUserAccount("Bala", "Iyer");

        List<Map<String, Object>> beforeAnon = listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        Map<String, Object> t1Before = getTeam(s.token(), s.auctionId(), t1).then().statusCode(200).extract().path("$");
        String t1Name = (String) t1Before.get("name");
        long t1Version = ((Number) t1Before.get("version")).longValue();
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);

        // Both unrelated user B and team owner O1 get 403 NOT_AUCTION_OWNER (ownership before lock)
        for (TestUser caller : new TestUser[] {b, o1}) {
            assertProblem(
                    postTeam(caller.accessToken(), s.auctionId(), teamBody("Sneaky XI", freshOwner().phone())),
                    403,
                    "NOT_AUCTION_OWNER");
            assertProblem(
                    putTeam(caller.accessToken(), s.auctionId(), t1, editTeamBody("Hacked " + t1Name, o1.phone(), t1Version)),
                    403,
                    "NOT_AUCTION_OWNER");
            assertProblem(deleteTeam(caller.accessToken(), s.auctionId(), t1), 403, "NOT_AUCTION_OWNER");
            assertProblem(
                    putLogo(caller.accessToken(), s.auctionId(), t1, logo, "hack.png", "image/png"),
                    403,
                    "NOT_AUCTION_OWNER");
        }

        // Unrelated user B gets 403 NOT_TEAM_OWNER on accept/reject
        assertProblem(accept(b.accessToken(), s.auctionId(), t1), 403, "NOT_TEAM_OWNER");
        assertProblem(reject(b.accessToken(), s.auctionId(), t1), 403, "NOT_TEAM_OWNER");

        // Teams and purse unchanged
        List<Map<String, Object>> afterAnon = listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        assertThat(afterAnon).isEqualTo(beforeAnon);
        afterAnon.forEach(team -> assertInitialPurse(team, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS));
    }

    @Test
    @Tag("AC-4")
    @Tag("AC-3")
    @Tag("BR-4")
    void completedTeamWritesStayLockedAndLeavePurseUnchanged() {
        Setup s = completedFixture();
        long t1 = s.team(0);
        long t2 = s.team(1);
        TestUser o1 = s.owner(0);
        TestUser b = registerUserAccount("Bala", "Iyer");

        List<Map<String, Object>> beforeAnon = listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        Map<String, Object> t1Before = getTeam(s.token(), s.auctionId(), t1).then().statusCode(200).extract().path("$");
        String t1Name = (String) t1Before.get("name");
        long t1Version = ((Number) t1Before.get("version")).longValue();
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);

        // Auctioneer A -> 409 AUCTION_LOCKED
        assertProblem(postTeam(s.token(), s.auctionId(), teamBody("After Complete", freshOwner().phone())), 409, "AUCTION_LOCKED");
        assertProblem(
                putTeam(s.token(), s.auctionId(), t1, editTeamBody("Renamed " + t1Name, o1.phone(), t1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(deleteTeam(s.token(), s.auctionId(), t2), 409, "AUCTION_LOCKED");
        assertProblem(putLogo(s.token(), s.auctionId(), t1, logo, "after.png", "image/png"), 409, "AUCTION_LOCKED");
        assertProblem(accept(o1.accessToken(), s.auctionId(), t1), 409, "AUCTION_LOCKED");
        assertProblem(reject(o1.accessToken(), s.auctionId(), t1), 409, "AUCTION_LOCKED");

        // Non-owner B & team owner O1 -> 403 NOT_AUCTION_OWNER
        for (TestUser caller : new TestUser[] {b, o1}) {
            assertProblem(postTeam(caller.accessToken(), s.auctionId(), teamBody("Blocked XI", freshOwner().phone())), 403, "NOT_AUCTION_OWNER");
            assertProblem(putTeam(caller.accessToken(), s.auctionId(), t1, editTeamBody("Blocked", o1.phone(), t1Version)), 403, "NOT_AUCTION_OWNER");
            assertProblem(deleteTeam(caller.accessToken(), s.auctionId(), t1), 403, "NOT_AUCTION_OWNER");
            assertProblem(putLogo(caller.accessToken(), s.auctionId(), t1, logo, "blocked.png", "image/png"), 403, "NOT_AUCTION_OWNER");
        }

        List<Map<String, Object>> afterAnon = listTeams(s.auctionId()).then().statusCode(200).extract().path("$");
        assertThat(afterAnon).isEqualTo(beforeAnon);
        afterAnon.forEach(team -> assertInitialPurse(team, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS));
    }

    // ------------------------------------------------------------------ EDGE cases

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void clientSuppliedPurseFieldsOnDraftCreateAndEditAreIgnored() {
        TestUser a = freshAuctioneer();
        TestUser o1 = freshOwner();
        TestUser o2 = freshOwner();
        Map<String, Object> auctionCreate = auctionBody(DEFAULT_MIN_PLAYERS, DEFAULT_MAX_PLAYERS, 1);
        auctionCreate.put("budgetPerTeam", DEFAULT_BUDGET);
        String auctionId = createAuctionId(a.accessToken(), auctionCreate);

        // Inject fake purse / spent / squadSize in POST .../teams
        Map<String, Object> tamperedPost = teamBody("Tampered Hawks", o1.phone());
        tamperedPost.put("purse", Map.of("budget", 999_999_999L, "spent", 50_000L, "remaining", 50_000L, "squadSize", 2, "maxPlayers", 99));
        tamperedPost.put("spent", 50_000L);
        tamperedPost.put("squadSize", 2);

        Response created = postTeam(a.accessToken(), auctionId, tamperedPost);
        created.then().statusCode(201);
        assertNoPurseKey(created.path("$"));
        long t1 = extractId(created);

        // Inject fake purse / spent / squadSize in PUT .../teams/{T1}
        Map<String, Object> tamperedPut = editTeamBody("Honest Hawks", o1.phone(), 0);
        tamperedPut.put("purse", Map.of("budget", 1L, "spent", 99_999L, "remaining", 1L, "squadSize", 3, "maxPlayers", 1));
        tamperedPut.put("spent", 99_999L);
        tamperedPut.put("squadSize", 3);

        Response edited = putTeam(a.accessToken(), auctionId, t1, tamperedPut);
        edited.then().statusCode(200);
        assertNoPurseKey(edited.path("$"));

        long t2 = extractId(createTeam(a.accessToken(), auctionId, "Clean Kings", o2.phone()));
        accept(o1.accessToken(), auctionId, t1).then().statusCode(200);
        accept(o2.accessToken(), auctionId, t2).then().statusCode(200);
        addPlayers(a.accessToken(), auctionId, DEFAULT_PLAYERS_FOR_TWO_TEAMS);
        start(a.accessToken(), auctionId).then().statusCode(200);

        // When LIVE, purse must be clean initial values from auction settings
        List<Map<String, Object>> teams = listTeams(auctionId).then().statusCode(200).extract().path("$");
        assertThat(teams).hasSize(2);
        teams.forEach(team -> assertInitialPurse(team, DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS));
        assertInitialPurse(getTeam(auctionId, t1).then().statusCode(200).extract().path("$"), DEFAULT_BUDGET, DEFAULT_MAX_PLAYERS);
    }

    @Test
    @Tag("EDGE")
    void liveAndCompletedTeamReadsRejectInvalidTokensAndCrossAuctionOrUnknownIds() throws Exception {
        Setup live1 = liveFixture();
        Setup live2 = liveFixture();
        Setup comp = completedFixture();

        // Malformed Bearer token on LIVE & COMPLETED reads -> 401 UNAUTHENTICATED without leaking purse
        for (String path : List.of(
                teamsPath(live1.auctionId()),
                teamPath(live1.auctionId(), live1.team(0)),
                teamsPath(comp.auctionId()),
                teamPath(comp.auctionId(), comp.team(0)))) {
            Response malformed = given().header("Authorization", "Bearer abc.def.ghi").get(path);
            assertProblem(malformed, 401, "UNAUTHENTICATED");
            assertThat(malformed.asString()).doesNotContain("\"purse\"");
        }

        // Wrong-key forged JWT on LIVE read -> 401 UNAUTHENTICATED
        long now = System.currentTimeMillis() / 1000;
        String iss = jwtPayload(live1.token()).str("iss");
        String wrongKey = signedJwt(
                "some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + randomForgedSub() + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss
                        + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        assertProblem(given().auth().oauth2(wrongKey).get(teamsPath(live1.auctionId())), 401, "UNAUTHENTICATED");
        assertProblem(given().auth().oauth2(wrongKey).get(teamPath(live1.auctionId(), live1.team(0))), 401, "UNAUTHENTICATED");

        // Cross-auction team ID on LIVE auction -> 404 TEAM_NOT_FOUND
        Response crossAuction = getTeam(live1.auctionId(), live2.team(0));
        assertProblem(crossAuction, 404, "TEAM_NOT_FOUND");
        assertThat(crossAuction.asString()).doesNotContain("\"purse\"");

        // Unknown auction ID -> 404 AUCTION_NOT_FOUND
        assertProblem(listTeams("ZZZZZZZZZZZZ"), 404, "AUCTION_NOT_FOUND");
        assertProblem(getTeam("ZZZZZZZZZZZZ", live1.team(0)), 404, "AUCTION_NOT_FOUND");
    }

    @Test
    @Tag("EDGE")
    void unknownOrInvalidTeamIdOnLiveAuctionReturns404TeamNotFound() {
        Setup s = liveFixture();
        for (String badTeamId : List.of("999999999", "0", "-1", "abc", "1.5", "99999999999999999999")) {
            Response response = getTeam(s.auctionId(), badTeamId);
            assertProblem(response, 404, "TEAM_NOT_FOUND");
            assertThat(response.asString()).doesNotContain("\"purse\"");
        }
    }
}
