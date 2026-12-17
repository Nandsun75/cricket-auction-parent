package com.cricketauction.functional;

import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.eligible;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.notEnoughPlayers;
import static com.cricketauction.functional.StartAuctionTestHelper.ownersDetail;
import static com.cricketauction.functional.StartAuctionTestHelper.ownersNotAccepted;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.status;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 races (BR-9, BR-2a): two Starts of one auction (AC-13), Start against a team add (AC-19) and Starts of
 * two auctions of one owner (AC-21). Each run uses a fresh auctioneer and one login per user, whose token all of its
 * concurrent requests reuse.
 */
@Tag("FEAT-008")
class FEAT008ConcurrencyFT extends FunctionalTestBase {

    private static final int RUNS = 20;

    private static int teamCount(Setup s) {
        Response teams = listTeams(s.token(), s.auctionId());
        teams.then().statusCode(200);
        List<Object> all = teams.path("$");
        return all.size();
    }

    @Test
    @Tag("AC-13")
    void twoConcurrentStartsOfOneAuctionGoLiveOnce() throws Exception {
        for (int run = 0; run < 5; run++) {
            Setup s = eligible();
            List<Response> r = together(() -> start(s.token(), s.auctionId()), () -> start(s.token(), s.auctionId()));
            List<Integer> codes = r.stream().map(Response::statusCode).sorted().toList();
            assertThat(codes).as("run %s", run).containsExactly(200, 409);
            Response loser = r.get(0).statusCode() == 409 ? r.get(0) : r.get(1);
            Response winner = r.get(0).statusCode() == 200 ? r.get(0) : r.get(1);
            assertProblem(loser, 409, "AUCTION_NOT_STARTABLE");
            assertThat((String) view(null, s.auctionId()).path("timing.startedAt"))
                    .isEqualTo(winner.path("timing.startedAt"));
        }
    }

    @Test
    @Tag("AC-19")
    void startAndATeamAddNeverBothSucceed() throws Exception {
        int startWon = 0;
        int addWon = 0;
        for (int run = 0; run < RUNS; run++) {
            Setup s = eligible();
            TestUser third = freshOwner();
            List<Response> r = together(
                    () -> start(s.token(), s.auctionId()),
                    () -> postTeam(s.token(), s.auctionId(), teamBody("Third Team", third.phone())));
            Response startResponse = r.get(0);
            Response addResponse = r.get(1);

            if (startResponse.statusCode() == 200) {
                assertProblem(addResponse, 409, "AUCTION_LOCKED");
                assertThat(teamCount(s)).as("run %s teams", run).isEqualTo(2);
                assertThat(status(s.auctionId())).isEqualTo("LIVE");
                startWon++;
            } else if (addResponse.statusCode() == 201) {
                assertProblem(startResponse, 409, "START_PRECONDITIONS_NOT_MET");
                assertThat((String) addResponse.path("owner.status")).isEqualTo("PENDING");
                assertThat((String) startResponse.path("detail")).isEqualTo(ownersDetail(1));
                List<Map<String, Object>> violations = startResponse.path("violations");
                // T = 3, P = 4, m = M = 2: R = 6, Y = 0, Z = 1 < m, W = 1.
                assertThat(violations).containsExactly(ownersNotAccepted(1, 0), notEnoughPlayers(3, 4, 6, null, null, 1));
                assertThat(teamCount(s)).as("run %s teams", run).isEqualTo(3);
                assertThat(status(s.auctionId())).isEqualTo("DRAFT");
                addWon++;
            } else {
                fail("run %s: start %s %s, team add %s %s", run, startResponse.statusCode(), startResponse.asString(),
                        addResponse.statusCode(), addResponse.asString());
            }
        }
        assertThat(startWon + addWon).isEqualTo(RUNS);
    }

    @Test
    @Tag("AC-21")
    void twoAuctionsOfOneOwnerStartedTogetherGiveExactlyOneLive() throws Exception {
        for (int run = 0; run < RUNS; run++) {
            TestUser a = freshAuctioneer();
            Setup s1 = eligible(a);
            Setup s2 = eligible(a);
            List<Response> r = together(
                    () -> start(a.accessToken(), s1.auctionId()), () -> start(a.accessToken(), s2.auctionId()));
            List<Integer> codes = r.stream().map(Response::statusCode).sorted().toList();
            assertThat(codes).as("run %s: %s / %s", run, r.get(0).asString(), r.get(1).asString())
                    .containsExactly(200, 409);
            int winner = r.get(0).statusCode() == 200 ? 0 : 1;
            String liveId = winner == 0 ? s1.auctionId() : s2.auctionId();
            String draftId = winner == 0 ? s2.auctionId() : s1.auctionId();
            Response loser = r.get(1 - winner);
            assertProblem(loser, 409, "OWNER_HAS_LIVE_AUCTION");
            assertThat((String) loser.path("liveAuctionId")).isEqualTo(liveId);
            assertThat(status(liveId)).isEqualTo("LIVE");
            assertThat(status(draftId)).isEqualTo("DRAFT");
        }
    }
}
