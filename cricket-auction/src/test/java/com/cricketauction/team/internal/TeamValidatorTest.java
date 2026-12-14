package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TeamValidatorTest {

    @Test
    void createTrimsValidNameAndKeeps50Chars() {
        String fifty = "A".repeat(50);
        TeamValidator.ValidTeam valid = TeamValidator.validateCreate(
                new TeamRequest("  " + fifty + "  ", "9876543210"));
        assertThat(valid.name()).isEqualTo(fifty);
        assertThat(valid.ownerPhone()).isEqualTo("9876543210");
        assertThat(valid.ownerPhoneE164()).isEqualTo("+919876543210");
    }

    @Test
    void createRejectsInvalidNames() {
        for (Object badName : new Object[] {null, "", "   ", "A".repeat(51), 123, Boolean.TRUE}) {
            assertFieldError(() -> TeamValidator.validateCreate(new TeamRequest(badName, "9876543210")), "name");
        }
    }

    @Test
    void createRejectsInvalidOwnerPhonesWithoutTrimming() {
        for (Object badPhone : new Object[] {
            null, "", "+919876543210", "98765 43210", " 9876543210", "987654321",
            "98765432101", "5876543210", 9876543210L
        }) {
            assertFieldError(() -> TeamValidator.validateCreate(new TeamRequest("Hawks", badPhone)), "ownerPhone");
        }
    }

    @Test
    void updateRejectsInvalidVersionValues() {
        for (Object badVersion : new Object[] {null, -1, -1L, "0", 1.5, Boolean.TRUE}) {
            assertFieldError(
                    () -> TeamValidator.validateUpdate(new UpdateTeamRequest("Hawks", "9876543210", badVersion)),
                    "version");
        }
        TeamValidator.ValidUpdate valid = TeamValidator.validateUpdate(
                new UpdateTeamRequest("Hawks", "9876543210", 0));
        assertThat(valid.version()).isZero();
    }

    @Test
    void parsePositiveTeamIdAcceptsOnlyPositiveWholeNumbers() {
        assertThat(TeamValidator.parsePositiveTeamId("1")).hasValue(1L);
        assertThat(TeamValidator.parsePositiveTeamId("42")).hasValue(42L);
        assertThat(TeamValidator.parsePositiveTeamId(null)).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("0")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("01")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("-5")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("abc")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("99999999999999999999")).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static void assertFieldError(Runnable call, String expectedField) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    List<Map<String, String>> fieldErrors =
                            (List<Map<String, String>>) api.properties().get("fieldErrors");
                    assertThat(fieldErrors).extracting(m -> m.get("field")).contains(expectedField);
                });
    }
}
