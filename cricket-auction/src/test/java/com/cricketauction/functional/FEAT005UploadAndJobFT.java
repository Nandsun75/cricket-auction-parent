package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.XLSX_MIME;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.awaitFinished;
import static com.cricketauction.functional.BulkUploadTestHelper.getJob;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.intPath;
import static com.cricketauction.functional.BulkUploadTestHelper.jobId;
import static com.cricketauction.functional.BulkUploadTestHelper.playerNamed;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-1 and BR-9, BR-10: a valid upload returns 202 with the job and its Location, the job reaches COMPLETED,
 * and the imported players look exactly like single adds. Plus file-name and part-type edges (BR-3: the file is
 * judged by its content, whatever its name).
 */
@Tag("FEAT-005")
class FEAT005UploadAndJobFT extends FunctionalTestBase {

    @Test
    @Tag("AC-1")
    void validUploadReturns202WithLocationAndTheJobCompletesWithThreePlayers() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = xlsx(
                FULL_HEADER,
                row("Rohit", "Sharma", "Batsman", "9876543210", 2000),
                row("Jasprit", "Bumrah", "Bowler", null, 5000),
                row("Hardik", "Pandya", "All-rounder", "9123456780", 1000));

        Response accepted = upload(a.accessToken(), auctionId, file);
        accepted.then()
                .statusCode(202)
                .body("jobId", notNullValue())
                .body("auctionId", equalTo(auctionId))
                .body("status", anyOf(equalTo("RUNNING"), equalTo("COMPLETED")));
        long jobId = jobId(accepted);
        assertThat(accepted.header("Location")).endsWith("/api/v1/auctions/" + auctionId + "/players/bulk/" + jobId);

        Response job = awaitFinished(a.accessToken(), auctionId, jobId);
        job.then()
                .statusCode(200)
                .body("jobId", equalTo((int) jobId))
                .body("auctionId", equalTo(auctionId))
                .body("status", equalTo("COMPLETED"))
                .body("totalRows", equalTo(3))
                .body("importedRows", equalTo(3))
                .body("failedRows", equalTo(0))
                .body("errors.size()", equalTo(0))
                .body("finishedAt", notNullValue())
                .body("createdAt", notNullValue());

        List<Map<String, Object>> players = players(a.accessToken(), auctionId);
        assertThat(players).hasSize(3);
        Map<String, Object> rohit = playerNamed(a.accessToken(), auctionId, "Rohit");
        assertThat(rohit)
                .containsEntry("lastName", "Sharma")
                .containsEntry("role", "BATSMAN")
                .containsEntry("phone", "9876543210")
                .containsEntry("basePrice", 2000)
                .containsEntry("status", "AVAILABLE")
                .containsEntry("photoUrl", null);
        assertThat(playerNamed(a.accessToken(), auctionId, "Jasprit"))
                .containsEntry("lastName", "Bumrah")
                .containsEntry("role", "BOWLER")
                .containsEntry("phone", null)
                .containsEntry("basePrice", 5000)
                .containsEntry("status", "AVAILABLE")
                .containsEntry("photoUrl", null);
        assertThat(playerNamed(a.accessToken(), auctionId, "Hardik"))
                .containsEntry("role", "ALL_ROUNDER")
                .containsEntry("phone", "9123456780")
                .containsEntry("basePrice", 1000);
    }

    @Test
    @Tag("AC-1")
    void finishedJobKeepsTheSameAnswerWhenReadAgainAndFinishedAtIsNotBeforeCreatedAt() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId, validFile(2));
        long jobId = ((Number) job.path("jobId")).longValue();

        Instant createdAt = Instant.parse(job.path("createdAt"));
        Instant finishedAt = Instant.parse(job.path("finishedAt"));
        assertThat(finishedAt).isAfterOrEqualTo(createdAt);

        Response again = getJob(a.accessToken(), auctionId, jobId);
        again.then().statusCode(200);
        assertThat((Map<String, Object>) again.path("$")).isEqualTo(job.path("$"));
    }

    @Test
    @Tag("BR-7")
    void errorEntriesHaveExactlyRowFieldAndMessage() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response job = importAndWait(a.accessToken(), auctionId,
                xlsx(FULL_HEADER, row(null, "Sharma", "Batsman", null, 1000)));
        List<Map<String, Object>> errors = job.path("errors");
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0)).containsOnlyKeys("row", "field", "message");
        assertThat(errors.get(0)).containsEntry("row", 2).containsEntry("field", "firstName");
    }

    @Test
    @Tag("BR-3")
    @Tag("EDGE")
    void aValidWorkbookIsAcceptedWhateverItsFileNameAndPartType() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);

        Response binName = upload(a.accessToken(), auctionId, validFile(1), "players.bin", "application/octet-stream");
        binName.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(binName)).then().body("importedRows", equalTo(1));

        Response csvName = upload(a.accessToken(), auctionId, validFile(1), "players.csv", "text/csv");
        csvName.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(csvName)).then().body("importedRows", equalTo(1));

        assertThat(players(a.accessToken(), auctionId)).hasSize(2);
    }

    @Test
    @Tag("EDGE")
    void plainFileNameIsReturnedAsSent() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response accepted = upload(a.accessToken(), auctionId, validFile(1), "players.xlsx", XLSX_MIME);
        accepted.then().statusCode(202).body("fileName", equalTo("players.xlsx"));
        awaitFinished(a.accessToken(), auctionId, jobId(accepted)).then().body("fileName", equalTo("players.xlsx"));
    }

    @Test
    @Tag("EDGE")
    void pathLikeFileNameIsNeverReturnedWithSlashes() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response accepted =
                upload(a.accessToken(), auctionId, validFile(1), "../../etc/team\\players.xlsx", XLSX_MIME);
        accepted.then().statusCode(202);
        Response job = awaitFinished(a.accessToken(), auctionId, jobId(accepted));
        String fileName = job.path("fileName");
        if (fileName != null) {
            assertThat(fileName).doesNotContain("/").doesNotContain("\\");
        }
        job.then().body("importedRows", equalTo(1));
    }

    @Test
    @Tag("EDGE")
    void fileNameLongerThan255CharactersIsCutTo255OrLess() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String longName = "p".repeat(300) + ".xlsx";
        Response accepted = upload(a.accessToken(), auctionId, validFile(1), longName, XLSX_MIME);
        accepted.then().statusCode(202);
        Response job = awaitFinished(a.accessToken(), auctionId, jobId(accepted));
        String fileName = job.path("fileName");
        if (fileName != null) {
            assertThat(fileName.length()).isLessThanOrEqualTo(255);
        }
        assertThat(intPath(job, "importedRows")).isEqualTo(1);
    }

    @Test
    @Tag("BR-10")
    void importedPlayersCanBeEditedAndDeletedLikeSingleAdds() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        importAndWait(a.accessToken(), auctionId,
                xlsx(FULL_HEADER, row("Rohit", "Sharma", "Batsman", null, 2000), row("Virat", null, "Batsman", null, 2000)));
        Map<String, Object> rohit = playerNamed(a.accessToken(), auctionId, "Rohit");
        Object id = rohit.get("id");
        Map<String, Object> edit = PlayerTestHelper.editPlayerBody(
                PlayerTestHelper.minimalPlayerBody("Rohit", "BOWLER"), rohit.get("version"));
        PlayerTestHelper.putPlayer(a.accessToken(), auctionId, id, edit).then().statusCode(200)
                .body("role", equalTo("BOWLER"));
        Object viratId = playerNamed(a.accessToken(), auctionId, "Virat").get("id");
        PlayerTestHelper.deletePlayer(a.accessToken(), auctionId, viratId).then().statusCode(204);
        assertThat(players(a.accessToken(), auctionId)).hasSize(1);
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void locationHeaderPointsAtTheJobThatGetReturns() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response accepted = upload(a.accessToken(), auctionId, validFile(1));
        accepted.then().statusCode(202).header("Location", endsWith("/players/bulk/" + jobId(accepted)));
        String location = accepted.header("Location");
        String path = location.substring(location.indexOf("/api/v1/"));
        io.restassured.RestAssured.given().auth().oauth2(a.accessToken()).get(path)
                .then().statusCode(200).body("jobId", equalTo((int) jobId(accepted)));
    }
}
