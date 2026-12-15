package com.cricketauction.functional;

import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.OwnerInvitationTestHelper.version;
import static com.cricketauction.functional.StartAuctionTestHelper.addTeam;
import static com.cricketauction.functional.StartAuctionTestHelper.assertRefused;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.notEnoughPlayers;
import static com.cricketauction.functional.StartAuctionTestHelper.notEnoughTeams;
import static com.cricketauction.functional.StartAuctionTestHelper.ownersDetail;
import static com.cricketauction.functional.StartAuctionTestHelper.ownersNotAccepted;
import static com.cricketauction.functional.StartAuctionTestHelper.playersDetail;
import static com.cricketauction.functional.StartAuctionTestHelper.playersDetailReduceMax;
import static com.cricketauction.functional.StartAuctionTestHelper.playersDetailReduceMin;
import static com.cricketauction.functional.StartAuctionTestHelper.playersDetailSetBoth;
import static com.cricketauction.functional.StartAuctionTestHelper.setup;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.teamsDetail;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 AC-1, AC-2, AC-6 to AC-10 and BR-4, BR-5: Start refused with 409 START_PRECONDITIONS_NOT_MET, the
 * violations (in the order NOT_ENOUGH_TEAMS, TEAM_OWNERS_NOT_ACCEPTED, NOT_ENOUGH_PLAYERS), the first violation's
 * detail, and every suggestion branch (Y, Z, W, none) with their boundaries. A refused auction stays DRAFT at the
 * same version.
 */
@Tag("FEAT-008")
class FEAT008EligibilityFT extends FunctionalTestBase {

    /** A DRAFT auction of a fresh auctioneer with {@code teams} teams whose owners stay PENDING. */
    private static Setup withPendingTeams(int m, int maxPerTeam, int acceptedTeams, int pendingTeams, int players) {
        Setup s = setup(m, maxPerTeam, acceptedTeams, players);
        for (int i = 0; i < pendingTeams; i++) {
            TestUser owner = freshOwner();
            s.owners().add(owner);
            s.teams().add(addTeam(s.a(), s.auctionId(), owner));
        }
        return s;
    }

    private static void refused(Setup s, String detail, List<Map<String, Object>> expected) {
        long version = auctionVersion(s.auctionId());
        assertRefused(start(s.token(), s.auctionId()), s.auctionId(), version, detail, expected);
    }

    // ---------------------------------------------------------------- AC-1 owners not accepted

    @Test
    @Tag("AC-1")
    void pendingAndRejectedOwnersBlockStartUntilEveryOwnerAccepts() {
        // m = M = 2, 3 teams: R = 6; 6 players are enough
        Setup s = withPendingTeams(2, 2, 1, 2, 6);
        reject(s.owner(2).accessToken(), s.auctionId(), s.team(2)).then().statusCode(200);

        refused(s, ownersDetail(2), List.of(ownersNotAccepted(1, 1)));

        accept(s.owner(1).accessToken(), s.auctionId(), s.team(1)).then().statusCode(200);
        TestUser o4 = freshOwner();
        var t3 = getTeam(s.token(), s.auctionId(), s.team(2));
        putTeam(s.token(), s.auctionId(), s.team(2), editTeamBody(t3.path("name"), o4.phone(), version(t3)))
                .then()
                .statusCode(200);
        // The new owner starts PENDING: still refused, now 1 pending and 0 rejected
        refused(s, ownersDetail(1), List.of(ownersNotAccepted(1, 0)));

        accept(o4.accessToken(), s.auctionId(), s.team(2)).then().statusCode(200);
        var started = start(s.token(), s.auctionId());
        started.then().statusCode(200);
        assertThat((String) started.path("status")).isEqualTo("LIVE");
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void onlyRejectedOwnersAreCountedAsRejected() {
        Setup s = withPendingTeams(2, 2, 0, 2, 4);
        reject(s.owner(0).accessToken(), s.auctionId(), s.team(0)).then().statusCode(200);
        reject(s.owner(1).accessToken(), s.auctionId(), s.team(1)).then().statusCode(200);
        refused(s, ownersDetail(2), List.of(ownersNotAccepted(0, 2)));
    }

    // ---------------------------------------------------------------- AC-2 violations together

    @Test
    @Tag("AC-2")
    void ownersViolationComesBeforePlayersViolation() {
        // m = 4, M = 5, 3 teams (one PENDING), 12 players: R = 14, X = 2, Y = 12 - 10 = 2
        Setup s = withPendingTeams(4, 5, 2, 1, 12);
        refused(
                s,
                ownersDetail(1),
                List.of(ownersNotAccepted(1, 0), notEnoughPlayers(3, 12, 14, 2, null, null)));
    }

    @Test
    @Tag("AC-2")
    void teamsViolationComesBeforeOwnersViolation() {
        Setup s = withPendingTeams(4, 5, 0, 1, 0);
        refused(s, teamsDetail(1), List.of(notEnoughTeams(1), ownersNotAccepted(1, 0)));
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void oneRejectedTeamGivesTeamsThenOwnersViolations() {
        Setup s = withPendingTeams(4, 5, 0, 1, 20);
        reject(s.owner(0).accessToken(), s.auctionId(), s.team(0)).then().statusCode(200);
        refused(s, teamsDetail(1), List.of(notEnoughTeams(1), ownersNotAccepted(0, 1)));
    }

    // ---------------------------------------------------------------- AC-6 fewer than 2 teams

    @Test
    @Tag("AC-6")
    void noTeamsNeedsTwoMoreTeamsWhateverThePlayers() {
        refused(setup(4, 5, 0, 0), teamsDetail(2), List.of(notEnoughTeams(0)));
        refused(setup(4, 5, 0, 30), teamsDetail(2), List.of(notEnoughTeams(0)));
    }

    @Test
    @Tag("AC-6")
    void oneAcceptedTeamNeedsOneMoreTeamAndNoPlayersCheck() {
        refused(setup(4, 5, 1, 0), teamsDetail(1), List.of(notEnoughTeams(1)));
        refused(setup(4, 5, 1, 30), teamsDetail(1), List.of(notEnoughTeams(1)));
    }

    // ---------------------------------------------------------------- AC-7 .. AC-10 suggestions

    @Test
    @Tag("AC-7")
    void suggestsReducingTheMinimum() {
        refused(
                setup(4, 5, 3, 12),
                playersDetailReduceMin(2, 2),
                List.of(notEnoughPlayers(3, 12, 14, 2, null, null)));
    }

    @Test
    @Tag("AC-8")
    void suggestsReducingTheMaximum() {
        // R = 2 * 5 + 2 = 12; Y = 8 - 10 < 1; Z = (8 - 2) / 2 = 3 >= m
        refused(
                setup(2, 5, 3, 8),
                playersDetailReduceMax(4, 3),
                List.of(notEnoughPlayers(3, 8, 12, null, 3, null)));
    }

    @Test
    @Tag("AC-9")
    void suggestsSettingMinAndMaxTogether() {
        // R = 3 * 5 + 4 = 19; Y < 1; Z = 6 / 3 = 2 < m; W = 10 / 4 = 2
        refused(
                setup(4, 5, 4, 10),
                playersDetailSetBoth(9, 2),
                List.of(notEnoughPlayers(4, 10, 19, null, null, 2)));
    }

    @Test
    @Tag("AC-10")
    void noSuggestionWhenNothingFits() {
        // R = 3 * 5 + 1 = 16; Y < 1; Z = 2 / 3 = 0 < m; W = 3 / 4 = 0
        refused(setup(1, 5, 4, 3), playersDetail(13), List.of(notEnoughPlayers(4, 3, 16, null, null, null)));
    }

    // ---------------------------------------------------------------- BR-4 boundaries of each branch

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void minimumSuggestionOfExactlyOne() {
        // T = 2, M = 5, m = 3, P = 6: R = 8, Y = 6 - 5 = 1
        refused(setup(3, 5, 2, 6), playersDetailReduceMin(2, 1), List.of(notEnoughPlayers(2, 6, 8, 1, null, null)));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void maximumSuggestionEqualToTheMinimum() {
        // T = 3, M = 5, m = 2, P = 6: R = 12, Y = -4, Z = (6 - 2) / 2 = 2 = m
        refused(setup(2, 5, 3, 6), playersDetailReduceMax(6, 2), List.of(notEnoughPlayers(3, 6, 12, null, 2, null)));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void maximumSuggestionJustBelowTheMinimumFallsBackToBoth() {
        // T = 3, M = 5, m = 3, P = 8: R = 13, Y = -2, Z = (8 - 3) / 2 = 2 < m, W = 8 / 3 = 2
        refused(setup(3, 5, 3, 8), playersDetailSetBoth(5, 2), List.of(notEnoughPlayers(3, 8, 13, null, null, 2)));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void bothSuggestionOfExactlyOne() {
        // T = 4, M = 5, m = 4, P = 4: R = 19, Y < 1, Z = 0, W = 1
        refused(setup(4, 5, 4, 4), playersDetailSetBoth(15, 1), List.of(notEnoughPlayers(4, 4, 19, null, null, 1)));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void twoTeamsAndNoPlayersGetNoSuggestion() {
        // T = 2, M = 5, m = 3, P = 0: R = 8, Y = -5, Z = -3, W = 0
        refused(setup(3, 5, 2, 0), playersDetail(8), List.of(notEnoughPlayers(2, 0, 8, null, null, null)));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void playersAddedAfterARefusalAreCountedAtTheNextStart() {
        Setup s = setup(4, 5, 3, 12);
        refused(s, playersDetailReduceMin(2, 2), List.of(notEnoughPlayers(3, 12, 14, 2, null, null)));
        addPlayers(s.token(), s.auctionId(), 1);
        refused(s, playersDetailReduceMin(1, 3), List.of(notEnoughPlayers(3, 13, 14, 3, null, null)));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void aRemovedTeamIsNotCounted() {
        Setup s = setup(2, 2, 3, 4);
        // 3 teams need R = 6; removing one team leaves 2 teams and R = 4
        refused(s, playersDetailSetBoth(2, 1), List.of(notEnoughPlayers(3, 4, 6, null, null, 1)));
        TeamTestHelper.deleteTeam(s.token(), s.auctionId(), s.team(2)).then().statusCode(204);
        start(s.token(), s.auctionId()).then().statusCode(200);
    }
}
