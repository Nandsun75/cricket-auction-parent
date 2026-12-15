package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.ROUND_MESSAGE;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.errorKeys;
import static com.cricketauction.functional.BulkUploadTestHelper.errors;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.intPath;
import static com.cricketauction.functional.BulkUploadTestHelper.playerNamed;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.XlsxBuilder.bool;
import static com.cricketauction.functional.XlsxBuilder.error;
import static com.cricketauction.functional.XlsxBuilder.formula;
import static com.cricketauction.functional.XlsxBuilder.stringFormula;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-4, AC-17 and BR-6 (phone, basePrice): numeric and text phone cells, the 10-digit limit, base price
 * empty / round / inside minBid..budget (auction minBid 1,000, budget 100,000), and cells that are not plain text or
 * numbers: formulas are never calculated (the story lets the app refuse the cell or read its saved value), true/false
 * and error cells are not text or digits, so they are row errors.
 */
@Tag("FEAT-005")
class FEAT005PhoneAndBasePriceFT extends FunctionalTestBase {

    // ---------------------------------------------------------------- phone

    @Test
    @Tag("AC-4")
    void numericTextAndBlankPhoneCellsImportAndLongOrFormattedPhonesFail() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Numeric", null, "Batsman", 9876543210L, null),
                row("Textcell", null, "Batsman", "9123456780", null),
                row("Blank", null, "Batsman", null, null),
                row("Formatted", null, "Batsman", "+91 98765 43210", null),
                row("Eleven", null, "Batsman", "98765432101", null)));
        job.then().body("importedRows", equalTo(3)).body("failedRows", equalTo(2));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("5:phone", "6:phone");
        for (Map<String, Object> error : errors(job)) {
            assertThat((String) error.get("message")).doesNotContainPattern("[0-9]");
        }
        assertThat(playerNamed(a.accessToken(), auctionId, "Numeric")).containsEntry("phone", "9876543210");
        assertThat(playerNamed(a.accessToken(), auctionId, "Textcell")).containsEntry("phone", "9123456780");
        assertThat(playerNamed(a.accessToken(), auctionId, "Blank")).containsEntry("phone", null);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void phoneOfOneDigitAndTenDigitsWithLeadingZeroImport() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER, row("Onedigit", null, "Batsman", "7", null), row("Zeroled", null, "Bowler", "0876500011", null)));
        job.then().body("importedRows", equalTo(2));
        assertThat(playerNamed(a.accessToken(), auctionId, "Onedigit")).containsEntry("phone", "7");
        assertThat(playerNamed(a.accessToken(), auctionId, "Zeroled")).containsEntry("phone", "0876500011");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void spacesAroundAPhoneAreTrimmedAndAWhitespaceOnlyPhoneMeansNoPhone() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER, row("Padded", null, "Batsman", "  9876543210  ", null), row("Spaces", null, "Bowler", "   ", null)));
        job.then().body("importedRows", equalTo(2)).body("failedRows", equalTo(0));
        assertThat(playerNamed(a.accessToken(), auctionId, "Padded")).containsEntry("phone", "9876543210");
        assertThat(playerNamed(a.accessToken(), auctionId, "Spaces")).containsEntry("phone", null);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void phonesWithDashesOrLettersFail() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Dashes", null, "Batsman", "98765-43210", null),
                row("Letters", null, "Batsman", "98765abcde", null)));
        job.then().body("importedRows", equalTo(0)).body("failedRows", equalTo(2));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("2:phone", "3:phone");
        for (Map<String, Object> error : errors(job)) {
            assertThat((String) error.get("message")).doesNotContainPattern("[0-9]");
        }
    }

    // ---------------------------------------------------------------- basePrice

    @Test
    @Tag("AC-17")
    void basePriceEmptyMinBidAndBudgetImportWhileBelowMinBidAndAboveBudgetFail() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a); // minBid 1,000, budget 100,000
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                List.of("firstName", "role", "basePrice"),
                row("Empty", "Batsman", null),
                row("Minbid", "Batsman", 1000),
                row("Budget", "Batsman", 100000),
                row("Below", "Batsman", 900),
                row("Above", "Batsman", 200000)));
        job.then().body("totalRows", equalTo(5)).body("importedRows", equalTo(3)).body("failedRows", equalTo(2));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("5:basePrice", "6:basePrice");
        assertThat(playerNamed(a.accessToken(), auctionId, "Empty")).containsEntry("basePrice", null);
        assertThat(playerNamed(a.accessToken(), auctionId, "Minbid")).containsEntry("basePrice", 1000);
        assertThat(playerNamed(a.accessToken(), auctionId, "Budget")).containsEntry("basePrice", 100000);
    }

    @Test
    @Tag("AC-17")
    void withoutABasePriceColumnRowsImportWithNoBasePrice() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        importAndWait(a.accessToken(), auctionId, xlsx(List.of("firstName", "role"), row("Aa", "Batsman"), row("Bb", "Bowler")))
                .then().body("importedRows", equalTo(2));
        for (Map<String, Object> player : players(a.accessToken(), auctionId)) {
            assertThat(player).containsEntry("basePrice", null);
        }
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void basePriceAsDigitTextOrRoundNumberImports() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                List.of("firstName", "role", "basePrice"),
                row("Text", "Batsman", "2000"),
                row("Padded", "Batsman", "  5000  "),
                row("Three", "Batsman", 3000),
                row("Fifty", "Batsman", 50000)));
        job.then().body("importedRows", equalTo(4)).body("failedRows", equalTo(0));
        assertThat(playerNamed(a.accessToken(), auctionId, "Text")).containsEntry("basePrice", 2000);
        assertThat(playerNamed(a.accessToken(), auctionId, "Padded")).containsEntry("basePrice", 5000);
        assertThat(playerNamed(a.accessToken(), auctionId, "Three")).containsEntry("basePrice", 3000);
        assertThat(playerNamed(a.accessToken(), auctionId, "Fifty")).containsEntry("basePrice", 50000);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void basePriceDecimalsTextWithLettersOrCommasNegativesAndNonRoundValuesFail() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                List.of("firstName", "role", "basePrice"),
                row("Decimal", "Batsman", 2000.5),
                row("Kilo", "Batsman", "2k"),
                row("Comma", "Batsman", "2,000"),
                row("Negative", "Batsman", -1000),
                row("Fifteen", "Batsman", 1500),
                row("Huge", "Batsman", 1_000_000_000L)));
        job.then().body("importedRows", equalTo(0)).body("failedRows", equalTo(6));
        assertThat(errorKeys(job))
                .containsExactlyInAnyOrder(
                        "2:basePrice", "3:basePrice", "4:basePrice", "5:basePrice", "6:basePrice", "7:basePrice");
        String fifteen = errors(job).stream()
                .filter(e -> Integer.valueOf(6).equals(e.get("row")))
                .map(e -> (String) e.get("message"))
                .findFirst()
                .orElseThrow();
        assertThat(fifteen).isEqualTo(ROUND_MESSAGE);
    }

    // ---------------------------------------------------------------- unusual cells

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void formulaCellsAreNeverCalculated() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        // The saved (cached) values differ on purpose from what the formulas would calculate.
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Formulaprice", null, "Batsman", null, formula("1000*5", "2000")),
                row(stringFormula("\"Ro\"&\"hit\"", "Virat"), null, "Batsman", null, null),
                row("Formulaphone", null, "Batsman", formula("9000000000+5", "9123456780"), null),
                row("Valid", null, "Batsman", null, 1000)));
        job.then().body("totalRows", equalTo(4));
        List<String> keys = errorKeys(job);
        List<Map<String, Object>> imported = players(a.accessToken(), auctionId);
        assertThat(imported).hasSize(intPath(job, "importedRows"));
        assertThat(imported).extracting(p -> p.get("firstName")).contains("Valid").doesNotContain("Rohit");
        assertThat(imported).extracting(p -> p.get("basePrice")).doesNotContain(5000);
        assertThat(imported).extracting(p -> p.get("phone")).doesNotContain("9000000005");

        assertRefusedOrSavedValue(keys, imported, "2:basePrice", "Formulaprice", "basePrice", 2000);
        assertRefusedOrSavedValue(keys, imported, "3:firstName", "Virat", "firstName", "Virat");
        assertRefusedOrSavedValue(keys, imported, "4:phone", "Formulaphone", "phone", "9123456780");
    }

    private static void assertRefusedOrSavedValue(
            List<String> errorKeys, List<Map<String, Object>> imported, String errorKey, String firstName,
            String field, Object savedValue) {
        List<Map<String, Object>> matches =
                imported.stream().filter(p -> firstName.equals(p.get("firstName"))).toList();
        if (errorKeys.contains(errorKey)) {
            assertThat(matches).as("a refused row is not imported").isEmpty();
        } else {
            assertThat(matches).as("row " + errorKey + " is either refused or imported with its saved value")
                    .hasSize(1);
            assertThat(matches.get(0).get(field)).isEqualTo(savedValue);
        }
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void trueFalseAndErrorCellsAreRowErrorsOnTheirField() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row(bool(true), null, "Batsman", null, null),
                row("Boolrole", null, bool(false), null, null),
                row("Errorphone", null, "Batsman", error("#N/A"), null),
                row("Errorprice", null, "Batsman", null, error("#DIV/0!")),
                row(bool(false), null, "Batsman", null, null),
                row("Boollast", bool(true), "Batsman", null, null),
                row("Boollast", bool(false), "Batsman", null, null),
                row(error("#N/A"), null, "Batsman", null, null),
                row("Errorlast", error("#REF!"), "Batsman", null, null)));
        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:role", "4:phone", "5:basePrice",
                        "6:firstName", "7:lastName", "8:lastName", "9:firstName", "10:lastName");
        job.then().body("importedRows", equalTo(0)).body("failedRows", equalTo(9));
    }
}
