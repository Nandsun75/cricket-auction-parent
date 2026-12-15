package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.errorKeys;
import static com.cricketauction.functional.BulkUploadTestHelper.errors;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.XlsxBuilder.bool;
import static com.cricketauction.functional.XlsxBuilder.error;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 BR-6 "not a name" (user, 2026-12-15) and AC-19: firstName and lastName refuse
 * TRUE/FALSE (cell or typed word, any case), error cells, numeric cells (dates included) and
 * digit-only text, with one shared message; a name whose first character is a digit is refused with
 * "must not start with a number"; other names with at least one letter are accepted.
 */
@Tag("FEAT-005")
class FEAT005NotANameFT extends FunctionalTestBase {

    static final String NOT_A_NAME_MESSAGE = "must be a name, not TRUE, FALSE, a number or an error value";
    static final String STARTS_WITH_NUMBER_MESSAGE = "must not start with a number";
    private static final List<String> NAME_ROLE_HEADER = List.of("firstName", "lastName", "role");

    @Test
    @Tag("AC-19")
    void wordsNumbersAndTrueFalseCellsAreNotNamesWhileNamesWithALetterImport() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row("TRUE", null, "Batsman"),
                row("false", null, "Batsman"),
                row(12345, null, "Batsman"),
                row("007", null, "Batsman"),
                row("1,000", null, "Batsman"),
                row("Virat", "True", "Batsman"),
                row("Virat", 18, "Batsman"),
                row("Rohit2", "Sharma", "Batsman"),
                row("Trueman", null, "Batsman"),
                row(bool(true), null, "Batsman")));

        job.then()
                .body("status", equalTo("COMPLETED"))
                .body("totalRows", equalTo(10))
                .body("importedRows", equalTo(2))
                .body("failedRows", equalTo(8));
        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:firstName", "4:firstName", "5:firstName",
                        "6:firstName", "7:lastName", "8:lastName", "11:firstName");
        assertThat(errors(job)).extracting(e -> e.get("message")).containsOnly(NOT_A_NAME_MESSAGE);

        List<Map<String, Object>> players = players(a.accessToken(), auctionId);
        assertThat(players)
                .extracting(p -> p.get("firstName") + "|" + p.get("lastName"))
                .containsExactlyInAnyOrder("Rohit2|Sharma", "Trueman|null");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void trueFalseWordsAreRefusedTrimmedAndInAnyCase() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row("  TRUE  ", null, "Batsman"),
                row("fAlSe", null, "Batsman"),
                row("Valid", "  false ", "Batsman"),
                row("Valid", "tRuE", "Batsman")));

        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:firstName", "4:lastName", "5:lastName");
        job.then().body("importedRows", equalTo(0));
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void digitOnlyTextWithSeparatorsIsNotAName() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row("12.5", null, "Batsman"),
                row("+91 98765", null, "Batsman"),
                row("1 000", null, "Batsman"),
                row("-5", null, "Batsman"),
                row("  42  ", null, "Batsman"),
                row("Valid", "9.99", "Batsman"),
                row("Valid", "0", "Batsman")));

        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:firstName", "4:firstName", "5:firstName",
                        "6:firstName", "7:lastName", "8:lastName");
        assertThat(errors(job)).extracting(e -> e.get("message")).containsOnly(NOT_A_NAME_MESSAGE);
        job.then().body("importedRows", equalTo(0));
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void numericAndDateCellsAreNotNames() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        // 46006 is 15 Dec 2025 as an Excel date serial: Excel stores dates as numbers.
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row(46006, null, "Batsman"),
                row(new BigDecimal("3.5"), null, "Batsman"),
                row(0, null, "Batsman"),
                row("Valid", new BigDecimal("46006.5"), "Batsman"),
                row("Valid", -7, "Batsman")));

        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:firstName", "4:firstName", "5:lastName",
                        "6:lastName");
        assertThat(errors(job)).extracting(e -> e.get("message")).containsOnly(NOT_A_NAME_MESSAGE);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void trueFalseAndErrorCellsInNamesUseTheSharedMessage() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row(bool(false), null, "Batsman"),
                row(error("#N/A"), null, "Batsman"),
                row("Valid", bool(true), "Batsman"),
                row("Valid", error("#DIV/0!"), "Batsman")));

        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:firstName", "4:lastName", "5:lastName");
        assertThat(errors(job)).extracting(e -> e.get("message")).containsOnly(NOT_A_NAME_MESSAGE);
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void namesWithAtLeastOneLetterImportEvenWithDigitsOrTheWordsInside() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row("True Blue", null, "Batsman"),
                row("Falsetto", "Trueman", "Batsman"),
                row("Kuldeep", "Yadav3", "Batsman"),
                row("R2D2", "X", "Batsman"),
                row("Mahi", "  ", "Batsman")));

        job.then().body("importedRows", equalTo(5)).body("failedRows", equalTo(0));
        assertThat(players(a.accessToken(), auctionId))
                .extracting(p -> p.get("firstName") + "|" + p.get("lastName"))
                .containsExactlyInAnyOrder("True Blue|null", "Falsetto|Trueman", "Kuldeep|Yadav3", "R2D2|X",
                        "Mahi|null");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void aRowWithANotANameFieldIsNeverPartlyImported() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Kuldeep", "FALSE", "Bowler", null, 1000),
                row("Ishan", "Kishan", "Wicket keeper", null, 1000)));

        assertThat(errorKeys(job)).containsExactly("2:lastName");
        assertThat(players(a.accessToken(), auctionId))
                .extracting(p -> p.get("firstName"))
                .containsExactly("Ishan");
    }

    @Test
    @Tag("AC-19")
    void namesStartingWithANumberAreRefused() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row("2Pac", null, "Batsman"),
                row("Virat", "7Kohli", "Batsman"),
                row("Rohit2", null, "Batsman")));

        job.then().body("importedRows", equalTo(1)).body("failedRows", equalTo(2));
        assertThat(errorKeys(job))
                .as("imported: %s", players(a.accessToken(), auctionId))
                .containsExactlyInAnyOrder("2:firstName", "3:lastName");
        assertThat(errors(job)).extracting(e -> e.get("message")).containsOnly(STARTS_WITH_NUMBER_MESSAGE);
        assertThat(players(a.accessToken(), auctionId))
                .extracting(p -> p.get("firstName"))
                .containsExactly("Rohit2");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void aLeadingDigitIsFoundAfterTrimmingAndDigitOnlyNamesKeepTheNotANameMessage() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                NAME_ROLE_HEADER,
                row("  7 Sharma", null, "Batsman"),
                row("3rd", "Man", "Batsman"),
                row("Valid", " 0Kumar", "Batsman"),
                row("007", null, "Batsman"),
                row("Valid", "12.5", "Batsman")));

        job.then().body("importedRows", equalTo(0));
        List<Map<String, Object>> errors = errors(job);
        assertThat(errors)
                .as("imported: %s", players(a.accessToken(), auctionId))
                .extracting(e -> e.get("row") + ":" + e.get("field") + ":" + e.get("message"))
                .containsExactlyInAnyOrder(
                        "2:firstName:" + STARTS_WITH_NUMBER_MESSAGE,
                        "3:firstName:" + STARTS_WITH_NUMBER_MESSAGE,
                        "4:lastName:" + STARTS_WITH_NUMBER_MESSAGE,
                        "5:firstName:" + NOT_A_NAME_MESSAGE,
                        "6:lastName:" + NOT_A_NAME_MESSAGE);
    }
}
