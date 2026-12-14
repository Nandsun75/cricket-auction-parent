package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table-driven checks of the start rules with the FEAT-008 / FEAT-017 examples. */
class StartEligibilityTest {

    @ParameterizedTest(name = "T={0} m={1} M={2} → R={3}")
    @CsvSource({
            "0, 4, 5, 9",   // fewer than 2 teams: M + m (E1-Q25, FEAT-017 AC-12)
            "1, 4, 5, 9",
            "2, 3, 5, 8",   // FEAT-008 AC-11
            "3, 4, 5, 14",  // FEAT-017 AC-11
            "4, 4, 5, 19",
            "4, 1, 5, 16"
    })
    void minPlayersToStart(int teams, int min, int max, int expected) {
        assertThat(StartEligibility.minPlayersToStart(teams, min, max)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "T={0} m={1} M={2} P={3} → Y={4} Z={5} W={6}")
    @CsvSource(nullValues = "-", value = {
            "3, 4, 5, 12, 2, -, -",   // FEAT-008 AC-7
            "3, 2, 5, 8, -, 3, -",    // FEAT-008 AC-8
            "4, 4, 5, 10, -, -, 2",   // FEAT-008 AC-9
            "4, 1, 5, 3, -, -, -",    // FEAT-008 AC-10
            "2, 3, 5, 7, 2, -, -",    // FEAT-008 AC-11 boundary, one short
            "2, 3, 5, 8, -, -, -",    // eligible: no suggestion
            "1, 4, 5, 0, -, -, -"     // fewer than 2 teams: no suggestion
    })
    void suggestionTriesYThenZThenW(int teams, int min, int max, int players,
                                    Integer y, Integer z, Integer w) {
        assertThat(StartEligibility.suggestion(teams, players, min, max))
                .isEqualTo(new StartEligibility.Suggestion(y, z, w));
    }

    @Test
    void readinessCountsTeamsFromOwnerStatusesAndNeedsEveryOwnerAccepted() {
        assertThat(StartEligibility.readiness(12, 4, 5, new OwnerStatusCounts(3, 0, 0)))
                .isEqualTo(new StartReadiness(3, 12, 14, 3, 0, 0, false));
        assertThat(StartEligibility.readiness(14, 4, 5, new OwnerStatusCounts(3, 0, 0)))
                .isEqualTo(new StartReadiness(3, 14, 14, 3, 0, 0, true));
        assertThat(StartEligibility.readiness(9, 4, 5, new OwnerStatusCounts(0, 2, 0)).eligible()).isFalse();
        assertThat(StartEligibility.readiness(9, 4, 5, new OwnerStatusCounts(1, 0, 1)))
                .isEqualTo(new StartReadiness(2, 9, 9, 1, 0, 1, false));
        assertThat(StartEligibility.readiness(9, 4, 5, new OwnerStatusCounts(2, 0, 0)).eligible()).isTrue();
        assertThat(StartEligibility.readiness(50, 4, 5, new OwnerStatusCounts(1, 0, 0)))
                .isEqualTo(new StartReadiness(1, 50, 9, 1, 0, 0, false));
        assertThat(StartEligibility.readiness(0, 4, 5, OwnerStatusCounts.ZERO))
                .isEqualTo(new StartReadiness(0, 0, 9, 0, 0, 0, false));
    }

    @Test
    void actionItemsForOneTeamPendingAndNoPlayers() {
        StartReadiness readiness = StartEligibility.readiness(0, 4, 5, new OwnerStatusCounts(0, 1, 0));

        assertThat(StartEligibility.actionItems(readiness, 4, 5)).containsExactly(
                new ActionItem(ActionItem.Code.ADD_TEAMS, 1, "Add 1 more team(s)"),
                new ActionItem(ActionItem.Code.OWNERS_PENDING, 1, "1 team owner(s) haven't accepted yet"));
    }

    @Test
    void actionItemsForPendingRejectedAndMissingPlayersInBr11Order() {
        StartReadiness readiness = StartEligibility.readiness(12, 4, 5, new OwnerStatusCounts(1, 1, 1));

        assertThat(StartEligibility.actionItems(readiness, 4, 5)).containsExactly(
                new ActionItem(ActionItem.Code.OWNERS_PENDING, 1, "1 team owner(s) haven't accepted yet"),
                new ActionItem(ActionItem.Code.OWNERS_REJECTED, 1,
                        "1 team owner(s) declined: change the owner or remove the team"),
                new ActionItem(ActionItem.Code.ADD_PLAYERS, 2,
                        "Add 2 more players or reduce min players per team to 2"));
    }

    @Test
    void addPlayersMessageCarriesEachSuggestionOrNone() {
        assertThat(addPlayers(8, 2, 5, 3)).isEqualTo("Add 4 more players or reduce max players per team to 3");
        assertThat(addPlayers(10, 4, 5, 4)).isEqualTo("Add 9 more players or set min and max players per team to 2");
        assertThat(addPlayers(3, 1, 5, 4)).isEqualTo("Add 13 more players");
    }

    @Test
    void noActionItemsWhenReadyAndNoTeamsItemWithZeroTeams() {
        StartReadiness ready = StartEligibility.readiness(14, 4, 5, new OwnerStatusCounts(3, 0, 0));
        assertThat(StartEligibility.actionItems(ready, 4, 5)).isEmpty();

        StartReadiness empty = StartEligibility.readiness(0, 4, 5, OwnerStatusCounts.ZERO);
        assertThat(StartEligibility.actionItems(empty, 4, 5)).containsExactly(
                new ActionItem(ActionItem.Code.ADD_TEAMS, 2, "Add 2 more team(s)"));
    }

    private static String addPlayers(int players, int min, int max, int acceptedTeams) {
        StartReadiness readiness = StartEligibility.readiness(
                players, min, max, new OwnerStatusCounts(acceptedTeams, 0, 0));
        List<ActionItem> items = StartEligibility.actionItems(readiness, min, max);
        assertThat(items).singleElement().extracting(ActionItem::code).isEqualTo(ActionItem.Code.ADD_PLAYERS);
        return items.getFirst().message();
    }
}
