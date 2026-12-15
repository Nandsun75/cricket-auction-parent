package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.addPlayersQuickly;
import static com.cricketauction.functional.BulkUploadTestHelper.awaitFinished;
import static com.cricketauction.functional.BulkUploadTestHelper.errorKeys;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.invalidRows;
import static com.cricketauction.functional.BulkUploadTestHelper.jobId;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validRows;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.freshPhoneWithLeadingDigit;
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
 * FEAT-005 AC-18 and BR-9a (player cap, as the story is written): current players + the file's <b>valid</b> rows may
 * reach 1,000 but not pass it (409 PLAYER_LIMIT_REACHED, no job, no player). Invalid rows, including a base price
 * outside minBid..budget, do not count; duplicate-phone rows are found only during the import, so they count.
 * Preconditions are built with a bulk import of plain valid rows.
 */
@Tag("FEAT-005")
class FEAT005CapFT extends FunctionalTestBase {

    @Test
    @Tag("AC-18")
    void validRowsOverTheCapAreRefusedAndExactlyReachingItIsAllowed() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 995);

        List<List<Object>> sixValidTwoInvalid = new ArrayList<>(validRows(6, "Six"));
        sixValidTwoInvalid.addAll(invalidRows(2));
        assertCapRefused(a, auctionId, xlsx(FULL_HEADER, sixValidTwoInvalid), 995);

        List<List<Object>> fiveValidThreeInvalid = new ArrayList<>(validRows(5, "Five"));
        fiveValidThreeInvalid.addAll(invalidRows(3));
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, fiveValidThreeInvalid));
        job.then().body("importedRows", equalTo(5)).body("failedRows", equalTo(3));
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);

        assertCapRefused(a, auctionId, xlsx(FULL_HEADER, validRows(1, "One")), 1_000);
    }

    @Test
    @Tag("BR-9a")
    @Tag("EDGE")
    void fullAuctionStillAcceptsAFileWhoseRowsAreAllInvalid() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 1_000);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, invalidRows(4)));

        job.then().body("importedRows", equalTo(0)).body("failedRows", equalTo(4));
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);
    }

    @Test
    @Tag("BR-9a")
    @Tag("EDGE")
    void notANameRowsDoNotCountTowardTheCap() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 999);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Lastone", null, "Batsman", null, null),
                row("TRUE", null, "Batsman", null, null),
                row("12345", null, "Batsman", null, null),
                row("Valid", "false", "Batsman", null, null)));

        assertThat(errorKeys(job)).containsExactlyInAnyOrder("3:firstName", "4:firstName", "5:lastName");
        job.then().body("importedRows", equalTo(1));
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);
    }

    @Test
    @Tag("BR-9a")
    @Tag("EDGE")
    void basePriceOutsideMinBidAndBudgetDoesNotCountTowardTheCap() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 998);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Validone", null, "Batsman", null, 1000),
                row("Validtwo", null, "Batsman", null, null),
                row("Belowmin", null, "Batsman", null, 900),
                row("Overbudget", null, "Batsman", null, 200000),
                row("Notround", null, "Batsman", null, 1500)));

        job.then().body("importedRows", equalTo(2)).body("failedRows", equalTo(3));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("4:basePrice", "5:basePrice", "6:basePrice");
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);
    }

    @Test
    @Tag("BR-9a")
    @Tag("EDGE")
    void duplicatePhoneRowsCountAsValidForTheCap() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 998);
        String phone = freshPhoneWithLeadingDigit('9');

        assertCapRefused(a, auctionId, xlsx(
                FULL_HEADER,
                row("Firstcopy", null, "Batsman", phone, null),
                row("Secondcopy", null, "Batsman", phone, null),
                row("Thirdcopy", null, "Batsman", phone, null)), 998);
    }

    @Test
    @Tag("BR-9a")
    @Tag("EDGE")
    void singleAddsCountAsCurrentPlayers() throws Exception {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 990);
        addPlayersQuickly(a.accessToken(), auctionId, 5);

        assertCapRefused(a, auctionId, xlsx(FULL_HEADER, validRows(6, "Over")), 995);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, validRows(5, "Fit")));
        job.then().body("importedRows", equalTo(5));
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);
    }

    @Test
    @Tag("BR-9a")
    @Tag("EDGE")
    void deletingPlayersMakesRoomAgain() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 1_000);
        assertCapRefused(a, auctionId, xlsx(FULL_HEADER, validRows(1, "Full")), 1_000);

        Object playerId = players(a.accessToken(), auctionId).get(0).get("id");
        PlayerTestHelper.deletePlayer(a.accessToken(), auctionId, playerId).then().statusCode(204);

        importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, validRows(1, "Room")))
                .then()
                .body("importedRows", equalTo(1));
        assertThat(players(a.accessToken(), auctionId)).hasSize(1_000);
    }

    @Test
    @Tag("BR-13")
    @Tag("EDGE")
    void invalidFileIsReportedBeforeTheCap() {
        TestUser a = auctioneer();
        String auctionId = auctionWithPlayers(a, 1_000);

        upload(a.accessToken(), auctionId, xlsx(List.of("lastName", "role"), validRows(3, "Nohead")))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("BULK_FILE_INVALID"));
    }

    // ---------------------------------------------------------------- helpers

    private static String auctionWithPlayers(TestUser a, int count) {
        String auctionId = createDraftAuction(a);
        Response accepted = upload(a.accessToken(), auctionId, xlsx(FULL_HEADER, validRows(count, "Seed")));
        accepted.then().statusCode(202);
        awaitFinished(a.accessToken(), auctionId, jobId(accepted), 60_000)
                .then()
                .body("status", equalTo("COMPLETED"))
                .body("importedRows", equalTo(count));
        return auctionId;
    }

    private static void assertCapRefused(TestUser a, String auctionId, byte[] file, int currentPlayers) {
        upload(a.accessToken(), auctionId, file)
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PLAYER_LIMIT_REACHED"))
                .body("currentPlayers", equalTo(currentPlayers))
                .body("maxPlayers", equalTo(1000))
                .body("jobId", equalTo(null))
                .body("requestId", notNullValue());
        assertThat(players(a.accessToken(), auctionId)).hasSize(currentPlayers);
    }
}
