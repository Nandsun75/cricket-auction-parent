package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import com.cricketauction.common.web.ApiException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** FEAT-027 (ADR-0027): the optional {@code maxRetainedPerTeam} setting and start eligibility with retained players. */
class RetainedAuctionRulesTest {

    @Test
    void maxRetainedPerTeamIsOptionalAndKeptWhenValid() {
        assertThat(AuctionValidator.validateCreate(request(null)).maxRetainedPerTeam()).isNull();
        assertThat(AuctionValidator.validateCreate(request(0)).maxRetainedPerTeam()).isZero();
        assertThat(AuctionValidator.validateCreate(request(1)).maxRetainedPerTeam()).isEqualTo(1);
        assertThat(AuctionValidator.validateCreate(request(15)).maxRetainedPerTeam()).isEqualTo(15);
    }

    @Test
    void maxRetainedPerTeamMustBeAJsonIntegerFrom0ToMaxPlayersPerTeam() {
        for (Object bad : List.of(-1, 16, 31, "2", 2.5, true)) {
            assertThatThrownBy(() -> AuctionValidator.validateCreate(request(bad)))
                    .as("maxRetainedPerTeam %s", bad)
                    .isInstanceOfSatisfying(ApiException.class, e -> {
                        assertThat(e.status().value()).isEqualTo(400);
                        assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                        assertThat(fields(e)).containsExactly("maxRetainedPerTeam");
                    });
        }
    }

    @ParameterizedTest(name = "T={0} m={1} M={2} P={3} r={4} → R={5} eligible={6}")
    @CsvSource({
            "2, 3, 5, 8, 0, 8, true",    // no retentions: R = (T − 1) × M + m
            "2, 3, 5, 6, 2, 6, true",    // two retained: R drops by 2
            "2, 3, 5, 5, 2, 6, false",   // one short of the lowered R
            "3, 4, 5, 10, 4, 10, true",  // FEAT-017 example 14 less 4 retained
            "2, 1, 1, 0, 6, 0, true"     // never below 0
    })
    void retainedPlayersLowerThePlayersNeededToStart(
            int teams, int min, int max, int players, int retained, int required, boolean eligible) {
        StartReadiness readiness = StartEligibility.readiness(
                players, retained, min, max, new OwnerStatusCounts(teams, 0, 0));

        assertThat(readiness.minPlayersToStart()).isEqualTo(required);
        assertThat(readiness.eligible()).isEqualTo(eligible);
        assertThat(readiness.retainedPlayers()).isEqualTo(retained);
    }

    @Test
    void notEnoughPlayersCountsShortfallAgainstTheLoweredRequirement() {
        StartReadiness readiness = StartEligibility.readiness(4, 2, 3, 5, new OwnerStatusCounts(2, 0, 0));

        List<StartViolation> violations = StartEligibility.violations(readiness, 3, 5);

        assertThat(violations).singleElement().isInstanceOfSatisfying(StartViolation.NotEnoughPlayers.class, v -> {
            assertThat(v.players()).isEqualTo(4);
            assertThat(v.requiredPlayers()).isEqualTo(6);
            assertThat(v.playersToAdd()).isEqualTo(2);
        });
        assertThat(StartEligibility.actionItems(readiness, 3, 5))
                .singleElement()
                .satisfies(item -> assertThat(item.count()).isEqualTo(2));
    }

    private static AuctionRequest request(Object maxRetained) {
        return new AuctionRequest(
                "City Premier League 2027",
                "2027-01-20T19:00:00+05:30",
                100_000,
                11,
                15,
                1_000,
                500,
                null,
                maxRetained);
    }

    @SuppressWarnings("unchecked")
    private static List<String> fields(ApiException e) {
        return ((List<Map<String, String>>) e.properties().get("fieldErrors")).stream()
                .map(m -> m.get("field"))
                .toList();
    }
}
