package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.ROUND_MESSAGE;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.errorKeys;
import static com.cricketauction.functional.BulkUploadTestHelper.errors;
import static com.cricketauction.functional.BulkUploadTestHelper.firstNames;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-2 and BR-6, BR-7: bad rows are skipped whole, valid rows import, the job reports importedRows,
 * failedRows and one error per failing field, and messages never repeat the cell value.
 */
@Tag("FEAT-005")
class FEAT005RowValidationFT extends FunctionalTestBase {

    private static final String NAME_30 = "Abcdefghijklmnopqrstuvwxyzabcd";
    private static final String NAME_31 = NAME_30 + "e";

    @Test
    @Tag("AC-2")
    void badRowsAreSkippedAndReportedOneErrorPerField() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = xlsx(
                FULL_HEADER,
                row("Rowtwo", "Valid", "Batsman", null, 1000), // row 2 valid
                row(null, "Blank", "Batsman", null, 1000), // row 3 blank firstName
                row("Rowfour", "Valid", "Bowler", null, 2000), // row 4 valid
                row("Rowfive", "Zero", "Batsman", null, 0), // row 5 basePrice 0
                row("Rowsix", "Notround", "Batsman", null, 2500), // row 6 basePrice 2,500
                row("Rowseven", "Keeper", "Keeper", null, 1000), // row 7 role Keeper
                row(NAME_31, "Both", "Batsman", null, 1500)); // row 8 two errors

        Response job = importAndWait(a.accessToken(), auctionId, file);
        job.then()
                .body("totalRows", equalTo(7))
                .body("importedRows", equalTo(2))
                .body("failedRows", equalTo(5));
        assertThat(errorKeys(job))
                .containsExactlyInAnyOrder(
                        "3:firstName", "5:basePrice", "6:basePrice", "7:role", "8:firstName", "8:basePrice");
        String rowSixMessage = errors(job).stream()
                .filter(e -> Integer.valueOf(6).equals(e.get("row")))
                .map(e -> (String) e.get("message"))
                .findFirst()
                .orElseThrow();
        assertThat(rowSixMessage).isEqualTo(ROUND_MESSAGE);
        assertThat(firstNames(a.accessToken(), auctionId)).containsExactlyInAnyOrder("Rowtwo", "Rowfour");
    }

    @Test
    @Tag("BR-7")
    void jobEndsCompletedWhenEveryRowFails() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row(null, "One", "Batsman", null, 1000),
                row("Two", null, "Striker", null, 1000),
                row("Three", null, "Bowler", "123456789012", 1000)));
        job.then()
                .body("status", equalTo("COMPLETED"))
                .body("totalRows", equalTo(3))
                .body("importedRows", equalTo(0))
                .body("failedRows", equalTo(3));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("2:firstName", "3:role", "4:phone");
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("BR-7")
    void aRowIsNeverPartlyImported() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER, row("Partial", "Row", "Batsman", "+91 98765 43210", 2000)));
        job.then().body("importedRows", equalTo(0)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("2:phone");
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void rowWithOnlyAPhoneFailsOnFirstNameAndRole() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER, row(null, null, null, "9876543210", null), row("Valid", null, "Bowler", null, null)));
        job.then().body("totalRows", equalTo(2)).body("importedRows", equalTo(1)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("2:firstName", "2:role");
    }

    // ---------------------------------------------------------------- firstName / lastName

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void firstNameOf30CharactersImportsAnd31Fails() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId,
                xlsx(FULL_HEADER, row(NAME_30, null, "Batsman", null, null), row(NAME_31, null, "Batsman", null, null)));
        job.then().body("importedRows", equalTo(1)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("3:firstName");
        assertThat(firstNames(a.accessToken(), auctionId)).containsExactly(NAME_30);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void namesAreTrimmedBeforeTheLengthCheck() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId,
                xlsx(FULL_HEADER, row("  " + NAME_30 + "  ", "  Sharma  ", "Batsman", null, null)));
        job.then().body("importedRows", equalTo(1));
        assertThat(playerNamed(a.accessToken(), auctionId, NAME_30)).containsEntry("lastName", "Sharma");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void whitespaceOnlyFirstNameFails() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, row("   ", "Sharma", "Batsman", null, null)));
        assertThat(errorKeys(job)).containsExactly("2:firstName");
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void unicodeLetterNamesImport() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, row("रोहित", "శర్మ", "Batsman", null, null)))
                .then().body("importedRows", equalTo(1));
        assertThat(playerNamed(a.accessToken(), auctionId, "रोहित")).containsEntry("lastName", "శర్మ");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void blankOrWhitespaceLastNameIsStoredAsNone() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        importAndWait(a.accessToken(), auctionId, xlsx(
                        FULL_HEADER, row("Nolast", null, "Batsman", null, null), row("Spacelast", "   ", "Bowler", null, null)))
                .then().body("importedRows", equalTo(2));
        assertThat(playerNamed(a.accessToken(), auctionId, "Nolast")).containsEntry("lastName", null);
        assertThat(playerNamed(a.accessToken(), auctionId, "Spacelast")).containsEntry("lastName", null);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void lastNameOf30CharactersImportsAnd31Fails() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER, row("Thirty", NAME_30, "Batsman", null, null), row("Thirtyone", NAME_31, "Batsman", null, null)));
        assertThat(errorKeys(job)).containsExactly("3:lastName");
        assertThat(playerNamed(a.accessToken(), auctionId, "Thirty")).containsEntry("lastName", NAME_30);
    }

    @Test
    @Tag("BR-7")
    @Tag("EDGE")
    void errorMessagesNeverRepeatTheCellValue() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Qwertyuiopasdfghjklzxcvbnmqwert", null, "Batsman", null, null),
                row("Valid", "Zxcvbnmasdfghjklqwertyuiopzxcvb", "Batsman", null, null),
                row("Valid", null, "Goalkeeper", null, null),
                row("Valid", null, "Batsman", "98765432101", null),
                row("Valid", null, "Batsman", null, "7777k")));
        List<Map<String, Object>> errors = errors(job);
        assertThat(errors).hasSize(5);
        for (Map<String, Object> error : errors) {
            String message = (String) error.get("message");
            assertThat(message)
                    .doesNotContain("Qwertyuiop")
                    .doesNotContain("Zxcvbnm")
                    .doesNotContain("Goalkeeper")
                    .doesNotContain("98765432101")
                    .doesNotContain("7777");
        }
    }
}
