package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.awaitFinished;
import static com.cricketauction.functional.BulkUploadTestHelper.getJob;
import static com.cricketauction.functional.BulkUploadTestHelper.submit;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.eligible;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-008 BR-3 and AC-25: Start while a bulk job of the auction is RUNNING → 409 BULK_UPLOAD_IN_PROGRESS, after
 * the job COMPLETED → 200; BR-10 places it after NOT_AUCTION_OWNER and OWNER_HAS_LIVE_AUCTION and before
 * START_PRECONDITIONS_NOT_MET. The test-only pacing property {@code app.player.bulk.batch-delay-ms} (FEAT-005) keeps
 * a job RUNNING long enough to be observed.
 */
@Tag("FEAT-008")
class FEAT008BulkJobFT extends FunctionalTestBase {

    private static final long LONG_WAIT_MS = 180_000;

    @DynamicPropertySource
    static void slowBatches(DynamicPropertyRegistry registry) {
        registry.add("app.player.bulk.batch-delay-ms", () -> "1500");
    }

    private static void assertRunning(TestUser a, String auctionId, long jobId) {
        getJob(a.accessToken(), auctionId, jobId).then().statusCode(200);
        assertThat((String) getJob(a.accessToken(), auctionId, jobId).path("status"))
                .as("job must still be RUNNING for this check")
                .isEqualTo("RUNNING");
    }

    @Test
    @Tag("AC-25")
    void startWaitsForARunningBulkJob() {
        TestUser a = freshAuctioneer();
        String auctionId = createAuction(a, 1, 1);
        fill(a, auctionId, 2, 2); // eligible: T = 2, m = M = 1, R = 2, P = 2
        long jobId = submit(a.accessToken(), auctionId, validFile(998));
        long version = auctionVersion(auctionId);

        assertRunning(a, auctionId, jobId);
        assertProblem(start(a.accessToken(), auctionId), 409, "BULK_UPLOAD_IN_PROGRESS");
        // BR-10: NOT_AUCTION_OWNER comes before BULK_UPLOAD_IN_PROGRESS.
        assertProblem(start(freshAuctioneer().accessToken(), auctionId), 403, "NOT_AUCTION_OWNER");
        assertRunning(a, auctionId, jobId);
        assertStillDraft(auctionId, version);

        Response job = awaitFinished(a.accessToken(), auctionId, jobId, LONG_WAIT_MS);
        assertThat((String) job.path("status")).isEqualTo("COMPLETED");
        Response started = start(a.accessToken(), auctionId);
        started.then().statusCode(200);
        assertThat((String) started.path("status")).isEqualTo("LIVE");
    }

    @Test
    @Tag("AC-25")
    @Tag("BR-10")
    void bulkJobComesAfterOwnerHasLiveAuctionAndBeforeEligibility() {
        TestUser a = freshAuctioneer();
        String noTeams = createAuction(a, 2, 2);
        long jobId = submit(a.accessToken(), noTeams, validFile(1_000));

        assertRunning(a, noTeams, jobId);
        // Not eligible (no teams) but the running job is reported first.
        Response refused = start(a.accessToken(), noTeams);
        assertProblem(refused, 409, "BULK_UPLOAD_IN_PROGRESS");
        assertThat((Object) refused.path("violations")).isNull();

        // The job blocks only its own auction.
        Setup other = eligible(a);
        start(a.accessToken(), other.auctionId()).then().statusCode(200);

        assertRunning(a, noTeams, jobId);
        Response ownerLive = start(a.accessToken(), noTeams);
        assertProblem(ownerLive, 409, "OWNER_HAS_LIVE_AUCTION");
        assertThat((String) ownerLive.path("liveAuctionId")).isEqualTo(other.auctionId());
        assertStillDraft(noTeams, 0);

        awaitFinished(a.accessToken(), noTeams, jobId, LONG_WAIT_MS);
    }
}
