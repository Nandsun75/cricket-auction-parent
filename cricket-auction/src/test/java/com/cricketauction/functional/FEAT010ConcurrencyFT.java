package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-010 races (BR-10): two concurrent Completes on one LIVE auction (AC-5, >= 10 runs), Complete racing a
 * player PUT (AC-15, >= 20 runs), and Complete racing a player POST (BR-10 edge). Every run uses a fresh
 * auctioneer and reuses that auctioneer's single access token across concurrent calls.
 */
@Tag("FEAT-010")
class FEAT010ConcurrencyFT extends FunctionalTestBase {

    private static final int DOUBLE_COMPLETE_RUNS = 10;
    private static final int COMPLETE_VS_EDIT_RUNS = 20;
    private static final int COMPLETE_VS_ADD_RUNS = 10;

    // ---------------------------------------------------------------- AC-5 Double Complete

    @Test
    @Tag("AC-5")
    @Tag("BR-10")
    void twoConcurrentCompletesSucceedExactlyOnce() throws Exception {
        for (int run = 0; run < DOUBLE_COMPLETE_RUNS; run++) {
            Fixture f = liveFixture();
            List<Response> r = together(() -> complete(f.token(), f.id()), () -> complete(f.token(), f.id()));

            List<Integer> codes = r.stream().map(Response::statusCode).sorted().toList();
            assertThat(codes)
                    .as("run %s: %s / %s", run, r.get(0).asString(), r.get(1).asString())
                    .containsExactly(200, 409);

            Response winner = r.get(0).statusCode() == 200 ? r.get(0) : r.get(1);
            Response loser = r.get(0).statusCode() == 409 ? r.get(0) : r.get(1);

            assertThat((String) winner.path("status")).isEqualTo("COMPLETED");
            assertProblem(loser, 409, "AUCTION_NOT_COMPLETABLE");

            Response viewed = view(null, f.id());
            assertThat((String) viewed.path("status")).isEqualTo("COMPLETED");
            assertThat((String) viewed.path("timing.completedAt")).isEqualTo(winner.path("timing.completedAt"));
            assertThat((Object) viewed.path("version")).isEqualTo(winner.path("version"));
            assertThat((List<?>) listPlayersByStatus(null, f.id(), "AVAILABLE").path("$"))
                    .as("run %s AVAILABLE players", run)
                    .isEmpty();
        }
    }

    // ---------------------------------------------------------------- AC-15 Complete vs player PUT

    @Test
    @Tag("AC-15")
    @Tag("BR-10")
    void completeRacingPlayerEditNeverProduces500OrLeavesAvailablePlayer() throws Exception {
        int editFirstCount = 0;
        int completeFirstCount = 0;

        for (int run = 0; run < COMPLETE_VS_EDIT_RUNS; run++) {
            Fixture f = liveFixture();
            long p1Id = f.player(0);
            Response p1Before = getPlayer(f.token(), f.id(), p1Id);
            String oldFirstName = p1Before.path("firstName");
            long versionBefore = ((Number) p1Before.path("version")).longValue();

            Map<String, Object> editBody = editPlayerBody(
                    validPlayerWithoutPhone("RenamedAfter", "Mehta", "BATSMAN", 2_000L), versionBefore);

            List<Response> r = together(
                    () -> complete(f.token(), f.id()), () -> putPlayer(f.token(), f.id(), p1Id, editBody));

            Response completeRes = r.get(0);
            Response editRes = r.get(1);

            assertThat(completeRes.statusCode())
                    .as("run %s complete: %s", run, completeRes.asString())
                    .isEqualTo(200);
            assertThat((String) completeRes.path("status")).isEqualTo("COMPLETED");
            assertThat(editRes.statusCode())
                    .as("run %s edit never 500: %s", run, editRes.asString())
                    .isNotEqualTo(500);

            Response p1After = getPlayer(f.token(), f.id(), p1Id);
            p1After.then().statusCode(200);

            if (editRes.statusCode() == 200) {
                // Outcome (a): edit landed first, then Complete marked P1 UNSOLD
                assertThat((String) p1After.path("firstName"))
                        .as("run %s (a) firstName", run)
                        .isEqualTo("RenamedAfter");
                assertThat((String) p1After.path("status"))
                        .as("run %s (a) status", run)
                        .isEqualTo("UNSOLD");
                assertThat(((Number) p1After.path("version")).longValue())
                        .as("run %s (a) version", run)
                        .isEqualTo(versionBefore + 2);
                editFirstCount++;
            } else if (editRes.statusCode() == 409) {
                // Outcome (b): Complete won first, edit saw COMPLETED and returned 409 AUCTION_LOCKED
                assertProblem(editRes, 409, "AUCTION_LOCKED");
                assertThat((String) p1After.path("firstName"))
                        .as("run %s (b) firstName", run)
                        .isEqualTo(oldFirstName);
                assertThat((String) p1After.path("status"))
                        .as("run %s (b) status", run)
                        .isEqualTo("UNSOLD");
                assertThat(((Number) p1After.path("version")).longValue())
                        .as("run %s (b) version", run)
                        .isEqualTo(versionBefore + 1);
                completeFirstCount++;
            } else {
                fail(
                        "run %s: unexpected edit status %s body=%s (complete=%s)",
                        run, editRes.statusCode(), editRes.asString(), completeRes.statusCode());
            }

            // Invariant: never an AVAILABLE player on a COMPLETED auction
            assertThat((List<?>) listPlayersByStatus(null, f.id(), "AVAILABLE").path("$"))
                    .as("run %s AVAILABLE players", run)
                    .isEmpty();
        }

        assertThat(editFirstCount + completeFirstCount).isEqualTo(COMPLETE_VS_EDIT_RUNS);
    }

    // ---------------------------------------------------------------- BR-10 Edge: Complete vs player POST

    @Test
    @Tag("BR-10")
    @Tag("EDGE")
    void completeRacingPlayerAddEitherMarksAddedPlayerUnsoldOrLocksAdd() throws Exception {
        for (int run = 0; run < COMPLETE_VS_ADD_RUNS; run++) {
            Fixture f = liveFixture();
            Map<String, Object> newPlayer = validPlayerWithoutPhone("Racer", "Singh", "BOWLER", 2_000L);

            List<Response> r = together(
                    () -> complete(f.token(), f.id()), () -> postPlayer(f.token(), f.id(), newPlayer));

            Response completeRes = r.get(0);
            Response addRes = r.get(1);

            assertThat(completeRes.statusCode())
                    .as("run %s complete: %s", run, completeRes.asString())
                    .isEqualTo(200);
            assertThat(addRes.statusCode())
                    .as("run %s add never 500: %s", run, addRes.asString())
                    .isNotEqualTo(500);

            if (addRes.statusCode() == 201) {
                long newId = ((Number) addRes.path("id")).longValue();
                Response after = getPlayer(f.token(), f.id(), newId);
                after.then().statusCode(200);
                assertThat((String) after.path("status"))
                        .as("run %s added player must be UNSOLD", run)
                        .isEqualTo("UNSOLD");
                assertThat(((Number) after.path("version")).longValue()).isEqualTo(1L);
                assertThat((List<?>) listPlayers(f.token(), f.id()).path("$")).hasSize(5);
            } else if (addRes.statusCode() == 409) {
                assertProblem(addRes, 409, "AUCTION_LOCKED");
                assertThat((List<?>) listPlayers(f.token(), f.id()).path("$")).hasSize(4);
            } else {
                fail("run %s: unexpected add status %s body=%s", run, addRes.statusCode(), addRes.asString());
            }

            assertThat((List<?>) listPlayersByStatus(null, f.id(), "AVAILABLE").path("$"))
                    .as("run %s AVAILABLE players", run)
                    .isEmpty();
        }
    }
}
