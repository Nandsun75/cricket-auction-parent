package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.XLSX_MIME;
import static com.cricketauction.functional.BulkUploadTestHelper.ascii;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.bulkPath;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.json;
import static com.cricketauction.functional.BulkUploadTestHelper.playerNamed;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-5, AC-6 and BR-3, BR-4, BR-5 (file and header): required columns, repeated columns, ignored columns,
 * files that are not a readable .xlsx (judged by content), the missing part, other content types, the first sheet
 * only, blank rows, and a zip bomb (400 BULK_FILE_INVALID, agreed with Sunil 2026-12-14). A refused file creates no
 * job and no player.
 */
@Tag("FEAT-005")
class FEAT005HeaderAndFileFT extends FunctionalTestBase {

    // ---------------------------------------------------------------- AC-5 header

    @Test
    @Tag("AC-5")
    void headerWithoutFirstNameIsRefusedAndTheDetailNamesTheColumn() {
        assertRefusedAsInvalid(xlsx(List.of("lastName", "role"), row("Sharma", "Batsman")), "firstname");
    }

    @Test
    @Tag("AC-5")
    void headerWithoutRoleIsRefusedAndTheDetailNamesTheColumn() {
        assertRefusedAsInvalid(xlsx(List.of("firstName", "lastName"), row("Rohit", "Sharma")), "role");
    }

    @Test
    @Tag("AC-5")
    void firstNameTwiceInDifferentSpellingsIsRefused() {
        assertRefusedAsInvalid(
                xlsx(List.of("firstName", "First Name", "role"), row("Rohit", "Rohit", "Batsman")), "firstname");
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void anOptionalColumnTwiceIsRefused() {
        assertRefusedAsInvalid(
                xlsx(List.of("firstName", "role", "phone", "Phone"), row("Rohit", "Batsman", "1", "2")), "phone");
        assertRefusedAsInvalid(
                xlsx(List.of("firstName", "role", "basePrice", "base_price"), row("Rohit", "Batsman", 1000, 1000)),
                "baseprice");
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void headerInRowTwoInsteadOfRowOneIsRefused() {
        byte[] file = XlsxBuilder.workbook()
                .rawSheet("Players", Arrays.asList(null, row("firstName", "role"), row("Rohit", "Batsman")))
                .build();
        assertRefusedAsInvalid(file, null);
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void unknownColumnsAreIgnoredEvenWhenRepeatedAndColumnsMayComeInAnyOrder() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                List.of("Notes", "role", "Team", "firstName", "Notes", "phone"),
                row("left arm", "Bowler", "Mumbai", "Jasprit", "fast", "9123456780")));
        job.then().body("totalRows", equalTo(1)).body("importedRows", equalTo(1));
        assertThat(playerNamed(a.accessToken(), auctionId, "Jasprit"))
                .containsEntry("role", "BOWLER")
                .containsEntry("phone", "9123456780")
                .containsEntry("lastName", null);
    }

    // ---------------------------------------------------------------- AC-6 not a workbook

    @Test
    @Tag("AC-6")
    void csvFileIsRefused() {
        assertRefusedAsInvalid(
                ascii("firstName,role\nRohit,Batsman\n"), "players.csv", "text/csv", null);
    }

    @Test
    @Tag("AC-6")
    void pdfRenamedToXlsxIsRefused() {
        assertRefusedAsInvalid(PlayerTestHelper.samplePdf(), "players.xlsx", XLSX_MIME, null);
    }

    @Test
    @Tag("AC-6")
    void corruptedXlsxIsRefused() {
        byte[] valid = validFile(3);
        byte[] truncated = Arrays.copyOf(valid, valid.length / 2);
        assertRefusedAsInvalid(truncated, "players.xlsx", XLSX_MIME, null);
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void zipThatIsNotAWorkbookIsRefused() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(ascii("<document>Rohit,Batsman</document>"));
            zip.closeEntry();
        }
        assertRefusedAsInvalid(out.toByteArray(), "players.xlsx", XLSX_MIME, null);
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void emptyFileIsRefusedAsInvalid() {
        assertRefusedAsInvalid(new byte[0], "players.xlsx", XLSX_MIME, null);
    }

    @Test
    @Tag("AC-6")
    void missingFilePartIsAValidationError() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        given().auth().oauth2(a.accessToken())
                .multiPart("document", "players.xlsx", validFile(1), XLSX_MIME)
                .post(bulkPath(auctionId))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("file"))
                .body("requestId", notNullValue());
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
        upload(a.accessToken(), auctionId, validFile(1)).then().statusCode(202);
    }

    @Test
    @Tag("AC-6")
    void jsonBodyIsUnsupportedMediaType() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        json(a.accessToken(), auctionId, Map.of("firstName", "Rohit", "role", "BATSMAN"))
                .then()
                .statusCode(415)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));
        given().auth().oauth2(a.accessToken())
                .contentType("text/plain")
                .body("firstName,role")
                .post(bulkPath(auctionId))
                .then()
                .statusCode(415)
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
        upload(a.accessToken(), auctionId, validFile(1)).then().statusCode(202);
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void zipBombIsRefusedAsInvalidAndTheAppKeepsWorking() {
        byte[] bomb = XlsxBuilder.workbook()
                .sheet("Players", List.of("firstName", "role"), List.of(row("Rohit", "Batsman")))
                .bomb(200 * 1024 * 1024)
                .build();
        assertThat(bomb.length).isLessThan(BulkUploadTestHelper.MAX_FILE_BYTES);
        assertRefusedAsInvalid(bomb, "players.xlsx", XLSX_MIME, null);

        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        importAndWait(a.accessToken(), auctionId, validFile(1)).then().body("importedRows", equalTo(1));
    }

    // ---------------------------------------------------------------- sheets and rows

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void onlyTheFirstSheetIsRead() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = XlsxBuilder.workbook()
                .sheet("First", List.of("firstName", "role"), List.of(row("Firstsheet", "Batsman")))
                .sheet("Second", List.of("firstName", "role"),
                        List.of(row("Secondone", "Bowler"), row("Secondtwo", "Bowler")))
                .build();
        importAndWait(a.accessToken(), auctionId, file).then().body("totalRows", equalTo(1)).body("importedRows", equalTo(1));
        assertThat(BulkUploadTestHelper.firstNames(a.accessToken(), auctionId)).containsExactly("Firstsheet");
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void dataOnlyOnTheSecondSheetIsRefusedAsHeaderMissing() {
        byte[] file = XlsxBuilder.workbook()
                .rawSheet("Empty", List.of())
                .sheet("Second", List.of("firstName", "role"), List.of(row("Rohit", "Batsman")))
                .build();
        assertRefusedAsInvalid(file, null);
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void rowsWithOnlyBlankOrIgnoredCellsAreNotCounted() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        List<List<Object>> rows = new ArrayList<>();
        rows.add(row("Real", "Batsman", null));
        rows.add(row(null, null, "only a note")); // only an ignored column
        rows.add(row("   ", "  ", null)); // whitespace only
        rows.add(null); // no cells at all
        rows.add(row("Another", "Bowler", null));
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(List.of("firstName", "role", "Notes"), rows));
        job.then().body("totalRows", equalTo(2)).body("importedRows", equalTo(2)).body("failedRows", equalTo(0));
    }

    // ---------------------------------------------------------------- helpers

    private void assertRefusedAsInvalid(byte[] file, String columnInDetail) {
        assertRefusedAsInvalid(file, "players.xlsx", XLSX_MIME, columnInDetail);
    }

    /** 400 BULK_FILE_INVALID, no player, and a following valid upload is accepted (no job was left running). */
    private void assertRefusedAsInvalid(byte[] file, String fileName, String mime, String columnInDetail) {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response refused = upload(a.accessToken(), auctionId, file, fileName, mime);
        refused.then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("BULK_FILE_INVALID"))
                .body("requestId", notNullValue());
        if (columnInDetail != null) {
            String detail = refused.path("detail");
            assertThat(detail).as("detail names the column").isNotNull();
            assertThat(detail.toLowerCase().replaceAll("[\\s_-]", "")).contains(columnInDetail);
        }
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
        upload(a.accessToken(), auctionId, validFile(1)).then().statusCode(202);
    }
}
