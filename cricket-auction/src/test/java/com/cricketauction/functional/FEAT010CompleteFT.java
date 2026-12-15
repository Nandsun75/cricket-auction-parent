package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.assertCompletedShape;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completePath;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.draftFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.instant;
import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.OwnerInvitationTestHelper.body;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-010 AC-1, AC-2, AC-3, AC-4, AC-7 (and BR-2, BR-4, BR-5, BR-6): completing a LIVE auction, exact timing
 * shape, unsold player transition and status filters, completing with nothing sold or zero players, non-completable
 * states (DRAFT / COMPLETED), and ignoring request body and Content-Type.
 */
@Tag("FEAT-010")
class FEAT010CompleteFT extends FunctionalTestBase {

    // ---------------------------------------------------------------- AC-1 Complete LIVE auction

    @Test
    @Tag("AC-1")
    @Tag("BR-6")
    void completingLiveAuctionReturnsCompletedWithExactTimingAndBumpsVersion() {
        Fixture f = liveFixture();
        Response before = view(f.token(), f.id());
        long versionBefore = ((Number) before.path("version")).longValue();
        Instant scheduledStartAt = instant(before, "timing.scheduledStartAt");
        Instant startedAt = instant(before, "timing.startedAt");

        Instant sentAt = Instant.now();
        Response completed = complete(f.token(), f.id());
        Instant receivedAt = Instant.now();

        completed.then().statusCode(200);
        assertThat(completed.header("X-Request-Id")).isNotBlank();

        Map<String, Object> completeBody = body(completed);
        assertCompletedShape(completeBody, true);
        assertThat(completeBody.get("id")).isEqualTo(f.id());
        assertThat(((Number) completeBody.get("version")).longValue()).isEqualTo(versionBefore + 1);
        assertThat(instant(completed, "timing.scheduledStartAt")).isEqualTo(scheduledStartAt);
        assertThat(instant(completed, "timing.startedAt")).isEqualTo(startedAt);
        Instant completedAt = instant(completed, "timing.completedAt");
        assertThat(completedAt).isAfterOrEqualTo(startedAt);
        assertThat(completedAt).isBetween(sentAt.minusSeconds(1), receivedAt.plusSeconds(1));

        // Anonymous GET returns the same auction with canManage = false
        Response anonGet = view(null, f.id());
        Map<String, Object> anonBody = body(anonGet);
        assertCompletedShape(anonBody, false);
        assertThat(anonBody.get("id")).isEqualTo(f.id());
        assertThat(((Number) anonBody.get("version")).longValue()).isEqualTo(versionBefore + 1);
        assertThat(anonGet.path("timing").toString()).isEqualTo(completed.path("timing").toString());
        assertThat((String) anonGet.path("timing.completedAt")).isEqualTo(completed.path("timing.completedAt"));
        assertThat((String) anonGet.path("timing.startedAt")).isEqualTo(completed.path("timing.startedAt"));
        assertThat((String) anonGet.path("timing.scheduledStartAt")).isEqualTo(completed.path("timing.scheduledStartAt"));

        // Owner GET has canManage = true; another user and a team owner get canManage = false
        TestUser b = registerUserAccount("Bala", "Murthy");
        assertCompletedShape(body(view(f.token(), f.id())), true);
        assertCompletedShape(body(view(b.accessToken(), f.id())), false);
        assertCompletedShape(body(view(f.owner(0).accessToken(), f.id())), false);
    }

    // ---------------------------------------------------------------- AC-2 Unsold players

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    void completingMarksAllAvailablePlayersUnsoldIncludingPlayerAddedWhileLive() {
        Fixture f = liveFixture();
        long p1Id = f.player(0);

        // Edit P1 once while LIVE (to test version > 0 incrementing) while keeping basePrice 2,000
        Map<String, Object> p1Edit = validPlayerWithoutPhone("ArjunEdited", "Mehta", "BATSMAN", 2_000L);
        p1Edit.put("phone", freshPhone());
        putPlayer(f.token(), f.id(), p1Id, editPlayerBody(p1Edit, 0)).then().statusCode(200);

        // Add P5 while LIVE
        Map<String, Object> p5Body = validPlayerWithoutPhone("Surya", "Yadav", "BATSMAN", 5_000L);
        p5Body.put("phone", freshPhone());
        long p5Id = createPlayerId(f.token(), f.id(), p5Body);

        // Snapshot all 5 players before Complete
        Response beforeList = listPlayers(f.token(), f.id());
        beforeList.then().statusCode(200);
        List<Map<String, Object>> beforePlayers = beforeList.path("$");
        assertThat(beforePlayers).hasSize(5);
        Map<Long, Map<String, Object>> beforeById = new LinkedHashMap<>();
        for (Map<String, Object> p : beforePlayers) {
            assertThat(p.get("status")).isEqualTo("AVAILABLE");
            beforeById.put(((Number) p.get("id")).longValue(), p);
        }
        assertThat(beforeById).containsKeys(p1Id, p5Id);

        complete(f.token(), f.id()).then().statusCode(200);

        // GET .../players shows all 5 as UNSOLD, version + 1, other fields unchanged
        Response afterList = listPlayers(f.token(), f.id());
        afterList.then().statusCode(200);
        List<Map<String, Object>> afterPlayers = afterList.path("$");
        assertThat(afterPlayers).hasSize(5);
        for (Map<String, Object> after : afterPlayers) {
            long id = ((Number) after.get("id")).longValue();
            Map<String, Object> before = beforeById.get(id);
            assertThat(before).isNotNull();
            assertThat(after.get("status")).isEqualTo("UNSOLD");
            assertThat(((Number) after.get("version")).longValue())
                    .isEqualTo(((Number) before.get("version")).longValue() + 1);
            assertThat(after.get("firstName")).isEqualTo(before.get("firstName"));
            assertThat(after.get("lastName")).isEqualTo(before.get("lastName"));
            assertThat(after.get("role")).isEqualTo(before.get("role"));
            assertThat(after.get("phone")).isEqualTo(before.get("phone"));
            assertThat(after.get("basePrice")).isEqualTo(before.get("basePrice"));
            assertThat(after.get("photoUrl")).isEqualTo(before.get("photoUrl"));
            assertThat(after.get("createdAt")).isEqualTo(before.get("createdAt"));
        }

        // P1 specifically kept basePrice = 2,000
        Map<String, Object> p1After = afterPlayers.stream()
                .filter(p -> ((Number) p.get("id")).longValue() == p1Id)
                .findFirst()
                .orElseThrow();
        assertThat(((Number) p1After.get("basePrice")).longValue()).isEqualTo(2_000L);

        // GET .../players?status=UNSOLD returns all 5; ?status=AVAILABLE returns []
        Response unsoldOwner = listPlayersByStatus(f.token(), f.id(), "UNSOLD");
        unsoldOwner.then().statusCode(200);
        List<Map<String, Object>> unsoldList = unsoldOwner.path("$");
        assertThat(unsoldList).hasSize(5);
        assertThat(unsoldList.stream().map(p -> ((Number) p.get("id")).longValue()).toList())
                .containsExactlyInAnyOrderElementsOf(beforeById.keySet());

        Response unsoldAnon = listPlayersByStatus(null, f.id(), "UNSOLD");
        unsoldAnon.then().statusCode(200);
        assertThat((List<?>) unsoldAnon.path("$")).hasSize(5);

        Response availableOwner = listPlayersByStatus(f.token(), f.id(), "AVAILABLE");
        availableOwner.then().statusCode(200);
        assertThat((List<?>) availableOwner.path("$")).isEmpty();

        Response availableAnon = listPlayersByStatus(null, f.id(), "AVAILABLE");
        availableAnon.then().statusCode(200);
        assertThat((List<?>) availableAnon.path("$")).isEmpty();
    }

    // ---------------------------------------------------------------- AC-3 Nothing sold / 0 players

    @Test
    @Tag("AC-3")
    @Tag("BR-5")
    void completingWithNothingSoldBelowMinPlayersPerTeamSucceeds() {
        Fixture f = liveFixture();
        // No player sold: both teams have 0 players (< minPlayersPerTeam = 2)
        Response completed = complete(f.token(), f.id());
        completed.then().statusCode(200);
        assertCompletedShape(body(completed), true);
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-5")
    void completingWithZeroPlayersSucceeds() {
        Fixture f = liveFixture();
        for (long playerId : f.playerIds()) {
            deletePlayer(f.token(), f.id(), playerId).then().statusCode(204);
        }
        assertThat((List<?>) listPlayers(f.token(), f.id()).path("$")).isEmpty();

        Response completed = complete(f.token(), f.id());
        completed.then().statusCode(200);
        assertCompletedShape(body(completed), true);

        assertThat((List<?>) listPlayers(f.token(), f.id()).path("$")).isEmpty();
        assertThat((List<?>) listPlayersByStatus(f.token(), f.id(), "UNSOLD").path("$")).isEmpty();
        assertThat((List<?>) listPlayersByStatus(f.token(), f.id(), "AVAILABLE").path("$")).isEmpty();
    }

    // ---------------------------------------------------------------- AC-4 State rules

    @Test
    @Tag("AC-4")
    @Tag("BR-2")
    void completingADraftAuctionIsNotCompletableAndLeavesItDraft() {
        // Both an empty DRAFT auction and an eligible DRAFT auction are rejected
        TestUser a = freshAuctioneer();
        String emptyDraft = createAuction(a, 2, 2);
        assertProblem(complete(a.accessToken(), emptyDraft), 409, "AUCTION_NOT_COMPLETABLE");
        assertStillDraft(emptyDraft, 0);

        Fixture eligibleDraft = draftFixture();
        long versionBefore = eligibleDraft.version();
        Response refused = complete(eligibleDraft.token(), eligibleDraft.id());
        assertProblem(refused, 409, "AUCTION_NOT_COMPLETABLE");
        assertStillDraft(eligibleDraft.id(), versionBefore);
        // Players remain AVAILABLE
        assertThat((List<?>) listPlayersByStatus(eligibleDraft.token(), eligibleDraft.id(), "AVAILABLE").path("$"))
                .hasSize(4);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-2")
    void completingACompletedAuctionAgainIsNotCompletableAndLeavesItUnchanged() {
        Fixture f = completedFixture();
        Response before = view(f.token(), f.id());
        String completedAtBefore = before.path("timing.completedAt");
        long versionBefore = ((Number) before.path("version")).longValue();
        String updatedAtBefore = before.path("updatedAt");
        List<Map<String, Object>> playersBefore = listPlayers(f.token(), f.id()).path("$");

        sleepMillis(30);
        Response again = complete(f.token(), f.id());
        assertProblem(again, 409, "AUCTION_NOT_COMPLETABLE");

        Response after = view(f.token(), f.id());
        assertThat((String) after.path("status")).isEqualTo("COMPLETED");
        assertThat((String) after.path("timing.completedAt")).isEqualTo(completedAtBefore);
        assertThat(((Number) after.path("version")).longValue()).isEqualTo(versionBefore);
        assertThat((String) after.path("updatedAt")).isEqualTo(updatedAtBefore);
        assertThat((List<Map<String, Object>>) listPlayers(f.token(), f.id()).path("$")).isEqualTo(playersBefore);
    }

    // ---------------------------------------------------------------- AC-7 Body and Content-Type ignored

    @Test
    @Tag("AC-7")
    @Tag("BR-1")
    void jsonBodyWithStatusDraftIsIgnored() {
        Fixture f = liveFixture();
        Response completed = given().auth().oauth2(f.token())
                .contentType("application/json")
                .body("{\"status\":\"DRAFT\"}")
                .post(completePath(f.id()));
        completed.then().statusCode(200);
        assertCompletedShape(body(completed), true);
    }

    @Test
    @Tag("AC-7")
    @Tag("BR-1")
    @Tag("EDGE")
    void invalidJsonAndOtherContentTypesAreIgnored() {
        Fixture invalidJson = liveFixture();
        given().auth().oauth2(invalidJson.token())
                .contentType("application/json")
                .body("{not json")
                .post(completePath(invalidJson.id()))
                .then()
                .statusCode(200);
        assertCompletedShape(body(view(invalidJson.token(), invalidJson.id())), true);

        Fixture plain = liveFixture();
        given().auth().oauth2(plain.token())
                .contentType("text/plain")
                .body("complete please")
                .post(completePath(plain.id()))
                .then()
                .statusCode(200);
        assertCompletedShape(body(view(plain.token(), plain.id())), true);

        Fixture xml = liveFixture();
        given().auth().oauth2(xml.token())
                .contentType("application/xml")
                .body("<complete/>")
                .post(completePath(xml.id()))
                .then()
                .statusCode(200);
        assertCompletedShape(body(view(xml.token(), xml.id())), true);
    }
}
