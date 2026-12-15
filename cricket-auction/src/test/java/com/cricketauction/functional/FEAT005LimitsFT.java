package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.MAX_FILE_BYTES;
import static com.cricketauction.functional.BulkUploadTestHelper.XLSX_MIME;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.awaitFinished;
import static com.cricketauction.functional.BulkUploadTestHelper.invalidRows;
import static com.cricketauction.functional.BulkUploadTestHelper.jobId;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.BulkUploadTestHelper.validRows;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-7 and BR-5 (limits): 5 MB = 5,242,880 bytes, 1 to 1,000 player rows. A file over the server's multipart
 * limit (above 10 MB) is also 413 BULK_FILE_TOO_LARGE (agreed with Sunil 2026-12-14).
 */
@Tag("FEAT-005")
class FEAT005LimitsFT extends FunctionalTestBase {

    @Test
    @Tag("AC-7")
    void fileOneByteOverFiveMegabytesIsTooLarge() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = XlsxBuilder.workbook()
                .sheet("Players", FULL_HEADER, validRows(3, "Big"))
                .buildOfExactSize(MAX_FILE_BYTES + 1);
        assertThat(file).hasSize(5_242_881);
        upload(a.accessToken(), auctionId, file)
                .then()
                .statusCode(413)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("BULK_FILE_TOO_LARGE"))
                .body("requestId", notNullValue());
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
        upload(a.accessToken(), auctionId, validFile(1)).then().statusCode(202);
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void fileOfExactlyFiveMegabytesIsAccepted() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = XlsxBuilder.workbook()
                .sheet("Players", FULL_HEADER, validRows(3, "Exact"))
                .buildOfExactSize(MAX_FILE_BYTES);
        assertThat(file).hasSize(5_242_880);
        Response accepted = upload(a.accessToken(), auctionId, file);
        accepted.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(accepted)).then().body("importedRows", equalTo(3));
    }

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void fileOverTheServerMultipartLimitIsAlsoTooLarge() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = new byte[PlayerTestHelper.OVER_MULTIPART_LIMIT_BYTES];
        upload(a.accessToken(), auctionId, file, "players.xlsx", XLSX_MIME)
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("BULK_FILE_TOO_LARGE"));
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("AC-7")
    void headerOnlyFileIsInvalid() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        upload(a.accessToken(), auctionId, xlsx(FULL_HEADER, List.of()))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("BULK_FILE_INVALID"));
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void headerFollowedOnlyByBlankRowsIsInvalid() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        List<List<Object>> rows = new ArrayList<>();
        rows.add(null);
        rows.add(row(null, " ", null, null, null));
        rows.add(null);
        upload(a.accessToken(), auctionId, xlsx(FULL_HEADER, rows))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("BULK_FILE_INVALID"));
    }

    @Test
    @Tag("AC-7")
    void oneThousandAndOneRowsAreInvalid() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        upload(a.accessToken(), auctionId, validFile(1_001))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("BULK_FILE_INVALID"));
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void invalidRowsCountTowardTheThousandRowLimit() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        List<List<Object>> rows = new ArrayList<>(validRows(990, "V"));
        rows.addAll(invalidRows(11));
        upload(a.accessToken(), auctionId, xlsx(FULL_HEADER, rows))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("BULK_FILE_INVALID"));
        assertThat(players(a.accessToken(), auctionId)).isEmpty();
    }

    @Test
    @Tag("AC-7")
    void exactlyOneThousandValidRowsImportOneThousandPlayers() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response accepted = upload(a.accessToken(), auctionId, validFile(1_000));
        accepted.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(accepted), 60_000)
                .then()
                .body("status", equalTo("COMPLETED"))
                .body("totalRows", equalTo(1_000))
                .body("importedRows", equalTo(1_000))
                .body("failedRows", equalTo(0));
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);
    }

    @Test
    @Tag("BR-5")
    @Tag("EDGE")
    void oneThousandRowsWithBlankRowsBetweenThemAreAccepted() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        List<List<Object>> rows = new ArrayList<>();
        for (List<Object> r : validRows(1_000, "B")) {
            rows.add(r);
            rows.add(null);
        }
        Response accepted = upload(a.accessToken(), auctionId, xlsx(FULL_HEADER, rows));
        accepted.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(accepted), 60_000)
                .then()
                .body("totalRows", equalTo(1_000))
                .body("importedRows", equalTo(1_000));
    }
}
