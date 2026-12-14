package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.BulkUploadTestHelper.XLSX_MIME;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.ascii;
import static com.cricketauction.functional.BulkUploadTestHelper.bulkPath;
import static com.cricketauction.functional.BulkUploadTestHelper.getJob;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.intPath;
import static com.cricketauction.functional.BulkUploadTestHelper.json;
import static com.cricketauction.functional.BulkUploadTestHelper.jobId;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.submit;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.uploadWithoutToken;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-005 AC-13, AC-14, AC-15 and BR-1 / BR-13 (access and check order): both endpoints are owner-only; unknown
 * auctions are 404 AUCTION_NOT_FOUND; a job id that is not a positive whole number, unknown, or of another auction is
 * 404 JOB_NOT_FOUND. Imported players count for {@code startReadiness.players}.
 */
@Tag("FEAT-005")
class FEAT005AccessFT extends FunctionalTestBase {

    // ---------------------------------------------------------------- AC-13 not the owner

    @Test
    @Tag("AC-13")
    void anotherUserCannotUploadOrReadAJob() {
        TestUser a = auctioneer();
        TestUser b = registerUserAccount("Bala", "Other");
        String auctionId = createDraftAuction(a);
        long jobId = submit(a.accessToken(), auctionId, validFile(2));

        upload(b.accessToken(), auctionId, validFile(2))
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("jobId", nullValue())
                .body("requestId", notNullValue());
        getJob(b.accessToken(), auctionId, jobId)
                .then()
                .statusCode(403)
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("jobId", nullValue())
                .body("importedRows", nullValue())
                .body("errors", nullValue());

        // No second job was created: A's job finishes alone with the 2 rows.
        Response job = BulkUploadTestHelper.awaitFinished(a.accessToken(), auctionId, jobId);
        job.then().body("importedRows", equalTo(2));
        assertThat(players(a.accessToken(), auctionId)).hasSize(2);
    }

    @Test
    @Tag("AC-13")
    @Tag("EDGE")
    void anotherUserGetsForbiddenEvenForAnUnknownJobOfTheAuction() {
        TestUser a = auctioneer();
        TestUser b = registerUserAccount("Bala", "Other");
        String auctionId = createDraftAuction(a);

        getJob(b.accessToken(), auctionId, 9_000_000_000L)
                .then()
                .statusCode(403)
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));
    }

    @Test
    @Tag("AC-13")
    @Tag("EDGE")
    void anotherUserIsForbiddenBeforeTheFileIsChecked() {
        TestUser a = auctioneer();
        TestUser b = registerUserAccount("Bala", "Other");
        String auctionId = createDraftAuction(a);

        upload(b.accessToken(), auctionId, ascii("not,a,workbook\n"), "players.xlsx", XLSX_MIME)
                .then()
                .statusCode(403)
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));
        upload(b.accessToken(), auctionId, new byte[5_500_000], "players.xlsx", XLSX_MIME)
                .then()
                .statusCode(403)
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"));
    }

    // ---------------------------------------------------------------- AC-14 not found

    @ParameterizedTest
    @ValueSource(strings = {"random", "1"})
    @Tag("AC-14")
    void unknownAuctionIsNotFoundForUploadAndJobRead(String kind) {
        TestUser a = auctioneer();
        String ownAuction = createDraftAuction(a);
        long realJob = submit(a.accessToken(), ownAuction, validFile(1));
        String unknown = "random".equals(kind) ? unknownAuctionId() : "1";

        upload(a.accessToken(), unknown, validFile(1))
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        getJob(a.accessToken(), unknown, realJob)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "1.5", "99999999999999999999", "9000000000"})
    @Tag("AC-14")
    void jobIdThatIsNotAPositiveWholeNumberOrUnknownIsJobNotFound(String jobId) {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        getJob(a.accessToken(), auctionId, jobId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("JOB_NOT_FOUND"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-14")
    void jobOfAnotherAuctionOfTheSameOwnerIsJobNotFound() {
        TestUser a = auctioneer();
        String first = createDraftAuction(a);
        String second = createDraftAuction(a);
        long jobOfSecond = submit(a.accessToken(), second, validFile(1));

        getJob(a.accessToken(), first, jobOfSecond)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("JOB_NOT_FOUND"));
        getJob(a.accessToken(), second, jobOfSecond).then().statusCode(200);
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void jobOfAnotherOwnersAuctionIsJobNotFoundUnderOwnAuction() {
        TestUser a = auctioneer();
        TestUser b = auctioneer();
        String auctionOfA = createDraftAuction(a);
        String auctionOfB = createDraftAuction(b);
        long jobOfB = submit(b.accessToken(), auctionOfB, validFile(1));

        getJob(a.accessToken(), auctionOfA, jobOfB)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("JOB_NOT_FOUND"));
    }

    @Test
    @Tag("BR-1")
    @Tag("EDGE")
    void jobOfADeletedAuctionIsAuctionNotFound() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response accepted = upload(a.accessToken(), auctionId, validFile(2));
        accepted.then().statusCode(202);
        long jobId = jobId(accepted);
        BulkUploadTestHelper.awaitFinished(a.accessToken(), auctionId, jobId)
                .then()
                .body("status", equalTo("COMPLETED"));

        deleteAuction(a.accessToken(), auctionId).then().statusCode(204);

        getJob(a.accessToken(), auctionId, jobId)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    // ---------------------------------------------------------------- AC-15 startReadiness

    @Test
    @Tag("AC-15")
    void importedPlayersCountInStartReadiness() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        postPlayer(a.accessToken(), auctionId, minimalPlayerBody("Single", "BOWLER")).then().statusCode(201);
        int before = intPath(getAuction(a.accessToken(), auctionId), "startReadiness.players");
        assertThat(before).isEqualTo(1);

        Response job = importAndWait(a.accessToken(), auctionId, validFile(4));
        int imported = intPath(job, "importedRows");

        int after = intPath(getAuction(a.accessToken(), auctionId), "startReadiness.players");
        assertThat(after).isEqualTo(before + imported).isEqualTo(5);
    }

    // ---------------------------------------------------------------- BR-13 check order

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void noTokenComesFirst() {
        String unknown = unknownAuctionId();
        uploadWithoutToken(unknown, ascii("not a workbook"))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
        given().contentType("application/json")
                .body(Map.of("file", "x"))
                .post(bulkPath(unknown))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void wrongContentTypeAndMissingPartComeBeforeTheAuctionCheck() {
        TestUser a = auctioneer();
        String unknown = unknownAuctionId();

        json(a.accessToken(), unknown, Map.of("file", "x"))
                .then()
                .statusCode(415)
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));
        given().auth()
                .oauth2(a.accessToken())
                .multiPart("document", "players.xlsx", validFile(1), XLSX_MIME)
                .post(bulkPath(unknown))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", org.hamcrest.Matchers.hasItem("file"));
    }

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void unknownAuctionComesBeforeTheFileCheck() {
        TestUser a = auctioneer();
        upload(a.accessToken(), unknownAuctionId(), ascii("not,a,workbook\n"), "players.xlsx", XLSX_MIME)
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void tooLargeComesBeforeNotAWorkbook() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        upload(a.accessToken(), auctionId, new byte[5_242_881], "players.xlsx", XLSX_MIME)
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("BULK_FILE_TOO_LARGE"));
    }
}
