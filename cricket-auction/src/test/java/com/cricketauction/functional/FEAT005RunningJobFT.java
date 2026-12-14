package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.BulkUploadTestHelper.XLSX_MIME;
import static com.cricketauction.functional.BulkUploadTestHelper.ascii;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.awaitFinished;
import static com.cricketauction.functional.BulkUploadTestHelper.getJob;
import static com.cricketauction.functional.BulkUploadTestHelper.jobId;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.minimalPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-005 AC-11, AC-12 and BR-11 (while a job is RUNNING): a second upload and deleting the auction → 409
 * BULK_UPLOAD_IN_PROGRESS; single adds and edits stay allowed; other auctions are not affected. The test-only pacing
 * property {@code app.player.bulk.batch-delay-ms} (named by the developer, off by default) keeps a 1,000-row job
 * RUNNING long enough to be observed.
 */
@Tag("FEAT-005")
class FEAT005RunningJobFT extends FunctionalTestBase {

    private static final long LONG_WAIT_MS = 180_000;

    @DynamicPropertySource
    static void slowBatches(DynamicPropertyRegistry registry) {
        registry.add("app.player.bulk.batch-delay-ms", () -> "1500");
    }

    @Test
    @Tag("AC-11")
    void secondUploadWhileRunningIsRefusedAndAllowedAfterTheJobEnds() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        long first = startRunningJob(a, auctionId);

        upload(a.accessToken(), auctionId, validFile(3))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("BULK_UPLOAD_IN_PROGRESS"))
                .body("jobId", nullValue())
                .body("requestId", notNullValue());

        awaitFinished(a.accessToken(), auctionId, first, LONG_WAIT_MS)
                .then()
                .body("status", equalTo("COMPLETED"))
                .body("importedRows", equalTo(1_000));
        // Only the first job's rows exist: the refused upload created no job.
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);

        String other = createDraftAuction(a);
        // The same owner's auction above is full; prove "after the job ends, an upload → 202" on a fresh one
        // as well as on this one with an all-invalid file (which does not count toward the cap).
        upload(a.accessToken(), auctionId, BulkUploadTestHelper.xlsx(
                        BulkUploadTestHelper.FULL_HEADER, BulkUploadTestHelper.invalidRows(1)))
                .then()
                .statusCode(202);
        upload(a.accessToken(), other, validFile(1)).then().statusCode(202);
    }

    @Test
    @Tag("AC-11")
    @Tag("EDGE")
    void afterAJobEndsTheSameAuctionAcceptsAnotherUpload() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        Response accepted = upload(a.accessToken(), auctionId, validFile(500));
        accepted.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(accepted), LONG_WAIT_MS)
                .then()
                .body("status", equalTo("COMPLETED"));

        upload(a.accessToken(), auctionId, validFile(2)).then().statusCode(202);
    }

    @Test
    @Tag("AC-12")
    void deletingTheAuctionWhileAJobRunsIsRefusedAndAllowedAfterwards() {
        TestUser a = auctioneer();
        TestUser owner = registerUserAccount("Team", "Owner");
        String auctionId = createDraftAuction(a);
        createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", owner.phone());
        long jobId = startRunningJob(a, auctionId);

        deleteAuction(a.accessToken(), auctionId)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("BULK_UPLOAD_IN_PROGRESS"));

        getAuction(a.accessToken(), auctionId).then().statusCode(200);
        assertThat((List<?>) listTeams(a.accessToken(), auctionId).path("$")).hasSize(1);
        assertThat(players(a.accessToken(), auctionId)).isNotEmpty();

        awaitFinished(a.accessToken(), auctionId, jobId, LONG_WAIT_MS)
                .then()
                .body("status", equalTo("COMPLETED"))
                .body("importedRows", equalTo(1_000));
        deleteAuction(a.accessToken(), auctionId).then().statusCode(204);
        getAuction(a.accessToken(), auctionId).then().statusCode(404);
    }

    @Test
    @Tag("BR-9")
    @Tag("EDGE")
    void runningJobBodyHasEmptyErrorsAndNoFinishedAt() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        long jobId = startRunningJob(a, auctionId);

        Response running = getJob(a.accessToken(), auctionId, jobId);
        running.then()
                .statusCode(200)
                .body("jobId", equalTo((int) jobId))
                .body("auctionId", equalTo(auctionId))
                .body("status", equalTo("RUNNING"))
                .body("fileName", equalTo("players.xlsx"))
                .body("errors", empty())
                .body("finishedAt", nullValue())
                .body("createdAt", notNullValue());
        Map<String, Object> body = running.path("$");
        assertThat(body).containsKeys("totalRows", "importedRows", "failedRows");

        awaitFinished(a.accessToken(), auctionId, jobId, LONG_WAIT_MS);
    }

    @Test
    @Tag("BR-11")
    @Tag("EDGE")
    void singleAddsAndEditsStayAllowedWhileAJobRuns() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        long jobId = startRunningJob(a, auctionId, 900);

        Response added = postPlayer(a.accessToken(), auctionId, minimalPlayerBody("Duringjob", "BOWLER"));
        added.then().statusCode(201);
        Object playerId = added.path("id");
        Object version = added.path("version");
        putPlayer(a.accessToken(), auctionId, playerId,
                        editPlayerBody(minimalPlayerBody("Editedduringjob", "BATSMAN"), version))
                .then()
                .statusCode(200);

        awaitFinished(a.accessToken(), auctionId, jobId, LONG_WAIT_MS)
                .then()
                .body("importedRows", equalTo(900));
        assertThat(players(a.accessToken(), auctionId)).hasSize(901);
    }

    @Test
    @Tag("BR-11")
    @Tag("EDGE")
    void anotherAuctionCanUploadWhileOneJobRuns() {
        TestUser a = auctioneer();
        String busy = createDraftAuction(a);
        String free = createDraftAuction(a);
        long busyJob = startRunningJob(a, busy);

        Response accepted = upload(a.accessToken(), free, validFile(2));
        accepted.then().statusCode(202);

        awaitFinished(a.accessToken(), free, jobId(accepted), LONG_WAIT_MS)
                .then()
                .body("importedRows", equalTo(2));
        awaitFinished(a.accessToken(), busy, busyJob, LONG_WAIT_MS);
    }

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void jobInProgressIsReportedBeforeAnInvalidFile() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        long jobId = startRunningJob(a, auctionId);

        upload(a.accessToken(), auctionId, ascii("not,a,workbook\n"), "players.xlsx", XLSX_MIME)
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("BULK_UPLOAD_IN_PROGRESS"));

        awaitFinished(a.accessToken(), auctionId, jobId, LONG_WAIT_MS);
    }

    @Test
    @Tag("AC-13")
    @Tag("EDGE")
    void anotherUserCannotReadARunningJob() {
        TestUser a = auctioneer();
        TestUser b = registerUserAccount("Bala", "Other");
        String auctionId = createDraftAuction(a);
        long jobId = startRunningJob(a, auctionId);

        getJob(b.accessToken(), auctionId, jobId)
                .then()
                .statusCode(403)
                .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                .body("importedRows", nullValue());

        awaitFinished(a.accessToken(), auctionId, jobId, LONG_WAIT_MS);
    }

    @Test
    @Tag("BR-11")
    @Tag("EDGE")
    void twoUploadsAtTheSameTimeStartOnlyOneJob() throws Exception {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        byte[] file = validFile(300);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Response> responses = new ArrayList<>();
        try {
            List<Callable<Response>> tasks = List.of(
                    () -> upload(a.accessToken(), auctionId, file), () -> upload(a.accessToken(), auctionId, file));
            for (Future<Response> f : pool.invokeAll(tasks)) {
                responses.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }

        List<Integer> statuses = responses.stream().map(Response::statusCode).toList();
        assertThat(statuses).containsExactlyInAnyOrder(202, 409);
        Response accepted = responses.stream().filter(r -> r.statusCode() == 202).findFirst().orElseThrow();
        Response refused = responses.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow();
        assertThat((String) refused.path("errorCode")).isEqualTo("BULK_UPLOAD_IN_PROGRESS");

        awaitFinished(a.accessToken(), auctionId, jobId(accepted), LONG_WAIT_MS)
                .then()
                .body("importedRows", equalTo(300));
        assertThat(players(a.accessToken(), auctionId)).hasSize(300);
    }

    // ---------------------------------------------------------------- helpers

    private static long startRunningJob(TestUser a, String auctionId) {
        return startRunningJob(a, auctionId, 1_000);
    }

    /** Uploads {@code rows} valid rows and asserts the job is still RUNNING right after the 202. */
    private static long startRunningJob(TestUser a, String auctionId, int rows) {
        Response accepted = upload(a.accessToken(), auctionId, validFile(rows));
        accepted.then().statusCode(202);
        long jobId = jobId(accepted);
        getJob(a.accessToken(), auctionId, jobId)
                .then()
                .statusCode(200)
                .body("status", equalTo("RUNNING"));
        return jobId;
    }
}
