package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.errorKeys;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.playerNamed;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-3 and BR-4, BR-6 (role): header names match ignoring case, spaces, hyphens and underscores; role cells
 * drop every non-letter and match the four roles ignoring case; other words fail with field {@code role}.
 */
@Tag("FEAT-005")
class FEAT005RoleSpellingsFT extends FunctionalTestBase {

    private static final String[] LETTERS = {"Aa", "Bb", "Cc", "Dd", "Ee", "Ff", "Gg", "Hh", "Ii", "Jj", "Kk", "Ll"};

    @Test
    @Tag("AC-3")
    void lenientHeaderAndRoleSpellingsImportWithBlankRowsNotCounted() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        List<String> header = List.of("BASEPRICE", "Role", "First Name");
        String[] roles = {
            "Batsman", "bowler", "All-rounder", "all rounder", "  all_rounder  ", "Wicket-keeper", "wicket keeper",
            "WICKET_KEEPER"
        };
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 0; i < roles.length; i++) {
            rows.add(row(1000, roles[i], "Player" + LETTERS[i]));
            rows.add(null); // a blank row between data rows
        }
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(header, rows));
        job.then().body("totalRows", equalTo(8)).body("importedRows", equalTo(8)).body("failedRows", equalTo(0));

        String[] expected = {
            "BATSMAN", "BOWLER", "ALL_ROUNDER", "ALL_ROUNDER", "ALL_ROUNDER", "WICKET_KEEPER", "WICKET_KEEPER",
            "WICKET_KEEPER"
        };
        for (int i = 0; i < roles.length; i++) {
            Map<String, Object> player = playerNamed(a.accessToken(), auctionId, "Player" + LETTERS[i]);
            assertThat(player.get("role")).as("role cell '%s'", roles[i]).isEqualTo(expected[i]);
            assertThat(player).containsEntry("lastName", null).containsEntry("phone", null).containsEntry("basePrice", 1000);
        }
    }

    @Test
    @Tag("AC-3")
    void oneWordSpellingsImportAsTheMatchingRole() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                List.of("firstName", "role"),
                row("Aa", "allRounder"),
                row("Bb", "Allrounder"),
                row("Cc", "wicketkeeper"),
                row("Dd", "Wicket-Keeper")));
        job.then().body("importedRows", equalTo(4));
        assertThat(playerNamed(a.accessToken(), auctionId, "Aa")).containsEntry("role", "ALL_ROUNDER");
        assertThat(playerNamed(a.accessToken(), auctionId, "Bb")).containsEntry("role", "ALL_ROUNDER");
        assertThat(playerNamed(a.accessToken(), auctionId, "Cc")).containsEntry("role", "WICKET_KEEPER");
        assertThat(playerNamed(a.accessToken(), auctionId, "Dd")).containsEntry("role", "WICKET_KEEPER");
    }

    @Test
    @Tag("AC-3")
    void otherWordsAndAnEmptyRoleFailWithFieldRole() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Aa", null, "WK", null, null),
                row("Bb", null, "Keeper", null, null),
                row("Cc", null, "Batter", null, null),
                row("Dd", null, "Bowling", null, null),
                row("Ee", "Emptyrole", null, null, null)));
        job.then().body("totalRows", equalTo(5)).body("importedRows", equalTo(0)).body("failedRows", equalTo(5));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("2:role", "3:role", "4:role", "5:role", "6:role");
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void nonLettersInsideARoleAreIgnored() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                List.of("firstName", "role"),
                row("Aa", "Bats man"),
                row("Bb", "B.O.W.L.E.R"),
                row("Cc", "wicket__keeper!"),
                row("Dd", "B4tsman")));
        job.then().body("importedRows", equalTo(3)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("5:role");
        assertThat(playerNamed(a.accessToken(), auctionId, "Aa")).containsEntry("role", "BATSMAN");
        assertThat(playerNamed(a.accessToken(), auctionId, "Bb")).containsEntry("role", "BOWLER");
        assertThat(playerNamed(a.accessToken(), auctionId, "Cc")).containsEntry("role", "WICKET_KEEPER");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void aNumberInTheRoleCellFailsWithFieldRole() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(List.of("firstName", "role"), row("Aa", 1)));
        assertThat(errorKeys(job)).containsExactly("2:role");
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void headerSpellingsWithUnderscoresHyphensAndSpacesAreMatched() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                Arrays.asList("first_name", "LAST-NAME", "  rOlE  ", "Phone", "base price"),
                row("Rohit", "Sharma", "Batsman", "9876543210", 2000)));
        job.then().body("importedRows", equalTo(1));
        assertThat(playerNamed(a.accessToken(), auctionId, "Rohit"))
                .containsEntry("lastName", "Sharma")
                .containsEntry("phone", "9876543210")
                .containsEntry("basePrice", 2000);
    }
}
