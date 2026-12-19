package com.cricketauction.functional;

import static com.cricketauction.functional.CaptaincyTestHelper.CAPTAIN;
import static com.cricketauction.functional.CaptaincyTestHelper.RETAINED;
import static com.cricketauction.functional.CaptaincyTestHelper.VICE;
import static com.cricketauction.functional.CaptaincyTestHelper.changeTo;
import static com.cricketauction.functional.CaptaincyTestHelper.retainAs;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveBiddingTestHelper.teamInState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.RetentionTestHelper.retain;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-035 (Live room full squad shows retained players with badges and price) black-box functional tests. The squad is
 * read through GET /auctions/{id}/players?soldTeamId={teamId}. Owned by the functional-tester agent.
 */
@Tag("FEAT-035")
class FEAT035LiveSquadFT extends FunctionalTestBase {

    private static final long CAPTAIN_PRICE = 20_000L;
    private static final long VICE_PRICE = 10_000L;
    private static final long PLAIN_PRICE = 5_000L;
    private static final long BOUGHT_PRICE = 1_000L;

    /** A started auction: team A retained C (captain), V (vice-captain) and R (plain); one player bought by bidding. */
    private record Live(Fixture f, long c, long v, long r, long bought, long buyerTeam) {}

    /** DRAFT fixture: two accepted teams, m = 1, M = 4, limit 3, ten players; A retains C, V and R. */
    private static Fixture draftWithRetentions() {
        Fixture f = RetentionTestHelper.fixture(100_000L, 1_000L, 1, 4, 3, 2, 10, true);
        retainAs(f.token(), f, f.team(0), f.player(0), CAPTAIN_PRICE, CAPTAIN).then().statusCode(201);
        retainAs(f.token(), f, f.team(0), f.player(1), VICE_PRICE, VICE).then().statusCode(201);
        retain(f.token(), f.id(), f.team(0), f.player(2), PLAIN_PRICE).then().statusCode(201);
        return f;
    }

    /** Starts the auction and sells one lot to the team at index {@code buyerIdx} for the minimum bid. */
    private static Live liveWithPurchase(Fixture f, int buyerIdx) {
        start(f.token(), f.id()).then().statusCode(200);
        Map<String, Object> state = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(state);
        long bought = lotPlayerIdOf(state);
        bid(f.owner(buyerIdx).accessToken(), f.id(), lotId, 0, BOUGHT_PRICE).then().statusCode(200);
        sold(f.token(), f.id(), lotId, 1).then().statusCode(200);
        return new Live(f, f.player(0), f.player(1), f.player(2), bought, f.team(buyerIdx));
    }

    private static Live liveSquadOfA() {
        return liveWithPurchase(draftWithRetentions(), 0);
    }

    private static Map<Long, Map<String, Object>> squadById(String token, Fixture f, long teamId) {
        Response response = listPlayersBySoldTeamId(token, f.id(), teamId);
        assertThat(response.statusCode()).as("status of %s", response.asString()).isEqualTo(200);
        List<Map<String, Object>> squad = response.path("$");
        Map<Long, Map<String, Object>> byId = new HashMap<>();
        for (Map<String, Object> p : squad) {
            byId.put(((Number) p.get("id")).longValue(), p);
        }
        assertThat(byId).as("no duplicates in %s", squad).hasSameSizeAs(squad);
        return byId;
    }

    private static void assertEntry(
            Map<String, Object> p, long teamId, boolean retained, String captaincy, long price) {
        assertThat(p.get("status")).isEqualTo("SOLD");
        assertThat(p.get("retained")).as("retained of %s", p).isEqualTo(retained);
        assertThat(p).as("entry %s", p).containsKey("captaincy");
        assertThat(p.get("captaincy")).as("captaincy of %s", p).isEqualTo(captaincy);
        assertThat(((Number) p.get("soldPrice")).longValue()).as("soldPrice of %s", p).isEqualTo(price);
        assertThat(((Number) p.get("soldTeamId")).longValue()).isEqualTo(teamId);
        assertThat(p.get("soldAt")).as("soldAt of %s", p).isNotNull();
    }

    /** The full squad of A as the story describes it (C, V, R retained, B bought) read as {@code token}. */
    private static void assertFullSquadOfA(String token, Live l, long rPrice) {
        long a = l.f().team(0);
        Map<Long, Map<String, Object>> squad = squadById(token, l.f(), a);
        assertThat(squad.keySet()).containsExactlyInAnyOrder(l.c(), l.v(), l.r(), l.bought());
        assertEntry(squad.get(l.c()), a, true, CAPTAIN, CAPTAIN_PRICE);
        assertEntry(squad.get(l.v()), a, true, VICE, VICE_PRICE);
        assertEntry(squad.get(l.r()), a, true, RETAINED, rPrice);
        assertEntry(squad.get(l.bought()), a, false, null, BOUGHT_PRICE);
    }

    // ---------------------------------------------------------------- AC-1

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("BR-2")
    void anonymousCallerSeesRetainedAndBoughtPlayersWithBadgesAndPrices() {
        Live l = liveSquadOfA();
        assertFullSquadOfA(null, l, PLAIN_PRICE);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-3")
    void squadReadIsStableAcrossRepeatedCalls() {
        Live l = liveSquadOfA();
        assertFullSquadOfA(null, l, PLAIN_PRICE);
        assertFullSquadOfA(null, l, PLAIN_PRICE);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void otherTeamsSquadDoesNotContainATeamsPlayers() {
        Live l = liveSquadOfA();
        assertThat(squadById(null, l.f(), l.f().team(1))).isEmpty();
    }

    // ---------------------------------------------------------------- AC-2

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void teamOwnersSeeTheSameSquad() {
        Live l = liveSquadOfA();
        assertFullSquadOfA(l.f().owner(0).accessToken(), l, PLAIN_PRICE);
        assertFullSquadOfA(l.f().owner(1).accessToken(), l, PLAIN_PRICE);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void theAuctioneerAndAnotherAuctioneerSeeTheSameSquad() {
        Live l = liveSquadOfA();
        TestUser other = freshAuctioneer();
        assertFullSquadOfA(l.f().token(), l, PLAIN_PRICE);
        assertFullSquadOfA(other.accessToken(), l, PLAIN_PRICE);
    }

    // ---------------------------------------------------------------- AC-3

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void priceChangedInDraftShowsWhileLive() {
        Fixture f = draftWithRetentions();
        changeTo(f.token(), f, f.team(0), f.player(2), 6_000L, null).then().statusCode(200);
        Live l = liveWithPurchase(f, 0);
        assertFullSquadOfA(null, l, 6_000L);
        assertFullSquadOfA(f.owner(1).accessToken(), l, 6_000L);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-2")
    void captainPriceChangedInDraftShowsWhileLiveWithItsBadge() {
        Fixture f = draftWithRetentions();
        changeTo(f.token(), f, f.team(0), f.player(0), 30_000L, CAPTAIN).then().statusCode(200);
        Live l = liveWithPurchase(f, 0);
        Map<Long, Map<String, Object>> squad = squadById(null, f, f.team(0));
        assertEntry(squad.get(l.c()), f.team(0), true, CAPTAIN, 30_000L);
        assertEntry(squad.get(l.v()), f.team(0), true, VICE, VICE_PRICE);
    }

    // ---------------------------------------------------------------- AC-4

    @Test
    @Tag("AC-4")
    @Tag("BR-1")
    void completedAuctionStillShowsRetainedPlayersWithBadgesAndPrices() {
        Live l = liveSquadOfA();
        complete(l.f().token(), l.f().id()).then().statusCode(200);
        assertFullSquadOfA(null, l, PLAIN_PRICE);
        assertFullSquadOfA(l.f().owner(0).accessToken(), l, PLAIN_PRICE);
        assertFullSquadOfA(freshAuctioneer().accessToken(), l, PLAIN_PRICE);
    }

    // ---------------------------------------------------------------- AC-5

    @Test
    @Tag("AC-5")
    @Tag("BR-1")
    @Tag("BR-2")
    void teamWithoutRetainedPlayersShowsOnlyBoughtPlayers() {
        // team B (index 1) buys the lot and retained nobody
        Live l = liveWithPurchase(draftWithRetentions(), 1);
        long b = l.f().team(1);
        Map<Long, Map<String, Object>> squad = squadById(null, l.f(), b);
        assertThat(squad.keySet()).containsExactly(l.bought());
        assertEntry(squad.get(l.bought()), b, false, null, BOUGHT_PRICE);

        // and A keeps its three retained players, none bought
        Map<Long, Map<String, Object>> squadA = squadById(null, l.f(), l.f().team(0));
        assertThat(squadA.keySet()).containsExactlyInAnyOrder(l.c(), l.v(), l.r());
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void teamWithNoPlayersAtAllHasAnEmptySquadWhileLive() {
        Fixture f = draftWithRetentions();
        start(f.token(), f.id()).then().statusCode(200);
        Response response = listPlayersBySoldTeamId(null, f.id(), f.team(1));
        response.then().statusCode(200);
        assertThat((List<?>) response.path("$")).isEmpty();
    }

    @Test
    @Tag("EDGE")
    void squadWithRetainedPlayersBeforeAnyBiddingShowsThemWhileLive() {
        Fixture f = draftWithRetentions();
        start(f.token(), f.id()).then().statusCode(200);
        Map<Long, Map<String, Object>> squad = squadById(null, f, f.team(0));
        assertThat(squad.keySet()).containsExactlyInAnyOrder(f.player(0), f.player(1), f.player(2));
        assertEntry(squad.get(f.player(0)), f.team(0), true, CAPTAIN, CAPTAIN_PRICE);
        assertEntry(squad.get(f.player(1)), f.team(0), true, VICE, VICE_PRICE);
        assertEntry(squad.get(f.player(2)), f.team(0), true, RETAINED, PLAIN_PRICE);
    }

    // ---------------------------------------------------------------- BR-4

    @Test
    @Tag("BR-4")
    @SuppressWarnings("unchecked")
    void liveStateCarriesOnlyTheSquadSizePerTeam() {
        Live l = liveSquadOfA();
        Map<String, Object> state = stateMap(getLiveState(l.f().token(), l.f().id()).then().statusCode(200).extract().response());
        Map<String, Object> teamA = teamInState(state, l.f().team(0));
        assertThat(((Number) teamA.get("squadSize")).intValue()).isEqualTo(4);
        assertThat(teamA).doesNotContainKeys("players", "squad", "retained", "captaincy");
    }

    // ---------------------------------------------------------------- errors

    @Test
    @Tag("EDGE")
    void unknownAuctionIsNotFound() {
        assertProblem(listPlayersBySoldTeamId(null, unknownAuctionId(), 1L), 404, "AUCTION_NOT_FOUND");
    }

    @Test
    @Tag("EDGE")
    void nonNumericSoldTeamIdIsRejected() {
        Fixture f = draftWithRetentions();
        Response response = authed(null)
                .get(AuctionTestHelper.AUCTIONS + "/" + f.id() + "/players?soldTeamId=abc");
        assertProblem(response, 400, "VALIDATION_FAILED");
    }
}
