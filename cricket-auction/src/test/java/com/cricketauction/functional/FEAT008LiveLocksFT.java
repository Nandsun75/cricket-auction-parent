package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.ROUND_AMOUNT_MESSAGE;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.BulkUploadTestHelper.awaitFinished;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.submit;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionBodyFor;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 BR-8 (edit matrix while LIVE): auction settings, auction delete, team add / edit / delete, owner change,
 * owner accept / reject and bulk upload → 409 AUCTION_LOCKED (AC-15, AC-16, AC-23, AC-24); players stay manageable
 * while AVAILABLE, with the round base-price rules (AC-17, AC-22); other users get 403 first (AC-18). AC-26 (team
 * logo) waits for FEAT-014. Every test starts a fresh auctioneer's auction (BR-11).
 */
@Tag("FEAT-008")
class FEAT008LiveLocksFT extends FunctionalTestBase {

    /** A LIVE auction: m = M = 2, two accepted teams, the players given; {@code body} is its create body. */
    private record Live(Setup s, Map<String, Object> body, List<Long> players) {

        String token() {
            return s.token();
        }

        String id() {
            return s.auctionId();
        }

        long version() {
            return ((Number) view(null, id()).path("version")).longValue();
        }
    }

    /** Players P1 (basePrice p1Price) and P2 (1,000) plus fillers up to four, then Start → 200. */
    private static Live live(long p1Price) {
        TestUser a = freshAuctioneer();
        Map<String, Object> body = auctionBodyFor(2, 2);
        String auctionId = createAuctionId(a.accessToken(), body);
        Setup s = fill(a, auctionId, 2, 0);
        long p1 = createPlayerId(a.accessToken(), auctionId, validPlayerWithoutPhone("P1", null, "BATSMAN", p1Price));
        long p2 = createPlayerId(a.accessToken(), auctionId, validPlayerWithoutPhone("P2", null, "BOWLER", 1_000L));
        addPlayers(a.accessToken(), auctionId, 2);
        start(a.accessToken(), auctionId).then().statusCode(200);
        return new Live(s, body, List.of(p1, p2));
    }

    private static Live live() {
        return live(1_000L);
    }

    private static Map<String, Object> withName(Map<String, Object> body, String name) {
        Map<String, Object> copy = new LinkedHashMap<>(body);
        copy.put("name", name);
        return copy;
    }

    private static List<Map<String, Object>> teams(Live l) {
        Response list = listTeams(l.token(), l.id());
        list.then().statusCode(200);
        return list.path("$");
    }

    private static Map<String, Object> auctionView(Live l) {
        return view(l.token(), l.id()).path("$");
    }

    // ---------------------------------------------------------------- AC-15 auction settings and delete

    @Test
    @Tag("AC-15")
    void auctionSettingsAndDeleteAreLocked() {
        Live l = live();
        long v = l.version();
        Map<String, Object> before = auctionView(l);

        assertProblem(putAuction(l.token(), l.id(), editBody(withName(l.body(), "Renamed Cup"), v)), 409, "AUCTION_LOCKED");
        assertProblem(putAuction(l.token(), l.id(), editBody(l.body(), v)), 409, "AUCTION_LOCKED");
        assertProblem(deleteAuction(l.token(), l.id()), 409, "AUCTION_LOCKED");

        assertThat(auctionView(l)).isEqualTo(before);
        assertThat(before.get("status")).isEqualTo("LIVE");
    }

    @Test
    @Tag("AC-15")
    @Tag("BR-8")
    void auctionEditChecksKeepTheEarlierOrderWhileLive() {
        Live l = live();
        long v = l.version();

        // FEAT-002 order: 400 validation comes before the 409 lock.
        Response invalid = putAuction(l.token(), l.id(), editBody(withName(l.body(), ""), v));
        assertProblem(invalid, 400, "VALIDATION_FAILED");
        // The lock comes before the version check: a stale version is still AUCTION_LOCKED.
        assertProblem(putAuction(l.token(), l.id(), editBody(l.body(), v - 1)), 409, "AUCTION_LOCKED");
        assertThat(l.version()).isEqualTo(v);
    }

    // ---------------------------------------------------------------- AC-16 teams

    @Test
    @Tag("AC-16")
    void teamAddEditAndDeleteAreLocked() {
        Live l = live();
        List<Map<String, Object>> before = teams(l);
        long t1 = l.s().team(0);
        long t2 = l.s().team(1);
        Response t1View = getTeam(l.token(), l.id(), t1);
        String t1Name = t1View.path("name");
        long t1Version = ((Number) t1View.path("version")).longValue();

        assertProblem(
                postTeam(l.token(), l.id(), teamBody("Late Comers", freshOwner().phone())), 409, "AUCTION_LOCKED");
        assertProblem(
                putTeam(l.token(), l.id(), t1, editTeamBody("Renamed " + t1Name, l.s().owner(0).phone(), t1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(deleteTeam(l.token(), l.id(), t2), 409, "AUCTION_LOCKED");

        assertThat(teams(l)).isEqualTo(before);
    }

    @Test
    @Tag("AC-16")
    @Tag("BR-8")
    void teamChecksKeepTheEarlierOrderWhileLive() {
        Live l = live();
        long t1 = l.s().team(0);
        List<Map<String, Object>> before = teams(l);

        // FEAT-003 order: 400 before the lock for an add; the lock before 404 TEAM_NOT_FOUND and the version check.
        Map<String, Object> noPhone = new HashMap<>();
        noPhone.put("name", "No Phone");
        assertProblem(postTeam(l.token(), l.id(), noPhone), 400, "VALIDATION_FAILED");
        assertProblem(
                putTeam(l.token(), l.id(), 999_999_999L, editTeamBody("Ghost", freshOwner().phone(), 0)),
                409,
                "AUCTION_LOCKED");
        assertProblem(deleteTeam(l.token(), l.id(), 999_999_999L), 409, "AUCTION_LOCKED");
        assertProblem(
                putTeam(l.token(), l.id(), t1, editTeamBody("Stale Name", l.s().owner(0).phone(), 0)),
                409,
                "AUCTION_LOCKED");

        assertThat(teams(l)).isEqualTo(before);
    }

    // ---------------------------------------------------------------- AC-17 players stay manageable

    @Test
    @Tag("AC-17")
    void availablePlayersCanStillBeAddedEditedGivenAPhotoAndDeleted() {
        Live l = live();
        long p1 = l.players().get(0);
        long p2 = l.players().get(1);
        long p1Version = ((Number) getPlayer(l.token(), l.id(), p1).path("version")).longValue();

        Response added = postPlayer(l.token(), l.id(), validPlayerWithoutPhone("P3", null, "BATSMAN", 1_000L));
        added.then().statusCode(201);
        long p3 = ((Number) added.path("id")).longValue();

        putPlayer(l.token(), l.id(), p1, editPlayerBody(validPlayerWithoutPhone("P1", null, "BATSMAN", 2_000L), p1Version))
                .then()
                .statusCode(200);
        putPhoto(l.token(), l.id(), p1, validSmallJpeg(), "p1.jpg", "image/jpeg").then().statusCode(200);
        deletePlayer(l.token(), l.id(), p2).then().statusCode(204);

        List<Map<String, Object>> after = players(l.token(), l.id());
        List<Long> ids = after.stream().map(p -> ((Number) p.get("id")).longValue()).toList();
        assertThat(ids).contains(p1, p3).doesNotContain(p2);
        Map<String, Object> p1After = after.stream()
                .filter(p -> ((Number) p.get("id")).longValue() == p1)
                .findFirst()
                .orElseThrow();
        assertThat(((Number) p1After.get("basePrice")).longValue()).isEqualTo(2_000L);
        assertThat(p1After.get("photoUrl")).isNotNull();
        assertThat(p1After.get("status")).isEqualTo("AVAILABLE");
        assertThat(view(null, l.id()).path("status").toString()).isEqualTo("LIVE");
    }

    @Test
    @Tag("BR-8")
    @Tag("EDGE")
    void playersCanBeDeletedBelowTheStartMinimumWhileLive() {
        // Q31: unsold players are mutable while LIVE even if fewer remain than the teams need.
        Live l = live();
        for (long p : l.players()) {
            deletePlayer(l.token(), l.id(), p).then().statusCode(204);
        }
        assertThat(players(l.token(), l.id())).hasSize(2);
        assertThat(view(null, l.id()).path("status").toString()).isEqualTo("LIVE");
    }

    // ---------------------------------------------------------------- AC-18 other users

    @Test
    @Tag("AC-18")
    void anotherUserGetsNotAuctionOwnerBeforeTheLock() {
        Live l = live();
        TestUser b = registerUserAccount("Bala", "Iyer");
        long v = l.version();
        int playersBefore = players(l.token(), l.id()).size();
        List<Map<String, Object>> teamsBefore = teams(l);

        assertProblem(putAuction(b.accessToken(), l.id(), editBody(l.body(), v)), 403, "NOT_AUCTION_OWNER");
        assertProblem(
                postTeam(b.accessToken(), l.id(), teamBody("Bala Team", freshOwner().phone())), 403, "NOT_AUCTION_OWNER");
        assertProblem(
                postPlayer(b.accessToken(), l.id(), validPlayerWithoutPhone("Bplayer", null, "BATSMAN", 1_000L)),
                403,
                "NOT_AUCTION_OWNER");
        // BR-8: ownership before state for the other locked writes too.
        assertProblem(deleteAuction(b.accessToken(), l.id()), 403, "NOT_AUCTION_OWNER");
        assertProblem(upload(b.accessToken(), l.id(), validFile(2)), 403, "NOT_AUCTION_OWNER");

        assertThat(l.version()).isEqualTo(v);
        assertThat(players(l.token(), l.id())).hasSize(playersBefore);
        assertThat(teams(l)).isEqualTo(teamsBefore);
    }

    // ---------------------------------------------------------------- AC-22 base price while LIVE

    @Test
    @Tag("AC-22")
    void basePriceRulesStillApplyWhileLive() {
        Live l = live(2_000L);
        long p1 = l.players().get(0);
        long p1Version = ((Number) getPlayer(l.token(), l.id(), p1).path("version")).longValue();
        int before = players(l.token(), l.id()).size();

        for (long price : new long[] {2_500L, 1_500L}) {
            Response r = postPlayer(l.token(), l.id(), validPlayerWithoutPhone("Oddprice", null, "BATSMAN", price));
            assertFieldError(r, "basePrice", ROUND_AMOUNT_MESSAGE);
        }
        assertThat(players(l.token(), l.id())).hasSize(before);

        Response edit = putPlayer(
                l.token(), l.id(), p1, editPlayerBody(validPlayerWithoutPhone("P1", null, "BATSMAN", 2_500L), p1Version));
        assertFieldError(edit, "basePrice", ROUND_AMOUNT_MESSAGE);
        Response p1After = getPlayer(l.token(), l.id(), p1);
        assertThat(((Number) p1After.path("basePrice")).longValue()).isEqualTo(2_000L);
        assertThat(((Number) p1After.path("version")).longValue()).isEqualTo(p1Version);

        Response bowler = postPlayer(l.token(), l.id(), validPlayerWithoutPhone("Fivek", null, "BOWLER", 5_000L));
        bowler.then().statusCode(201);
        assertThat((String) bowler.path("status")).isEqualTo("AVAILABLE");
        Map<String, Object> bowlerBody = bowler.path("$");
        assertThat(bowlerBody).doesNotContainKey("startReadiness");
        assertThat(auctionView(l)).doesNotContainKeys("startReadiness", "actionItems");

        // Rev5: below minBid (1,000) or above the budget (100,000).
        for (long price : new long[] {500L, 200_000L}) {
            Response r = postPlayer(l.token(), l.id(), validPlayerWithoutPhone("Outrange", null, "BATSMAN", price));
            assertProblem(r, 400, "VALIDATION_FAILED");
            List<String> fields = r.path("fieldErrors[*].field");
            assertThat(fields).contains("basePrice");
        }

        Response noPrice = postPlayer(l.token(), l.id(), validPlayerWithoutPhone("Noprice", null, "BATSMAN", null));
        noPrice.then().statusCode(201);
        assertThat((Object) noPrice.path("basePrice")).isNull();
        assertThat(players(l.token(), l.id())).hasSize(before + 2);
    }

    private static void assertFieldError(Response r, String field, String message) {
        assertProblem(r, 400, "VALIDATION_FAILED");
        List<String> messages = r.path("fieldErrors[?(@.field == '" + field + "')].message");
        assertThat(messages).containsExactly(message);
    }

    // ---------------------------------------------------------------- AC-23 owners frozen

    @Test
    @Tag("AC-23")
    void ownerAcceptRejectAndOwnerChangeAreLocked() {
        Live l = live();
        long t1 = l.s().team(0);
        TestUser o1 = l.s().owner(0);
        TestUser b = registerUserAccount("Bala", "Iyer");

        assertProblem(accept(o1.accessToken(), l.id(), t1), 409, "AUCTION_LOCKED");
        assertProblem(reject(o1.accessToken(), l.id(), t1), 409, "AUCTION_LOCKED");
        assertProblem(accept(b.accessToken(), l.id(), t1), 403, "NOT_TEAM_OWNER");
        assertProblem(reject(b.accessToken(), l.id(), t1), 403, "NOT_TEAM_OWNER");

        Response t1View = getTeam(l.token(), l.id(), t1);
        long t1Version = ((Number) t1View.path("version")).longValue();
        assertProblem(
                putTeam(l.token(), l.id(), t1, editTeamBody(t1View.path("name"), freshOwner().phone(), t1Version)),
                409,
                "AUCTION_LOCKED");

        Response after = getTeam(l.token(), l.id(), t1);
        assertThat((String) after.path("owner.status")).isEqualTo("ACCEPTED");
        assertThat(((Number) after.path("version")).longValue()).isEqualTo(t1Version);
    }

    // ---------------------------------------------------------------- AC-24 bulk upload

    @Test
    @Tag("AC-24")
    void bulkUploadIsLockedAndCreatesNoJob() {
        Live l = live();
        List<Map<String, Object>> before = players(l.token(), l.id());

        Response r = upload(l.token(), l.id(), validFile(3));
        assertProblem(r, 409, "AUCTION_LOCKED");
        assertThat((Object) r.path("jobId")).isNull();
        assertThat(players(l.token(), l.id())).isEqualTo(before);
    }

    @Test
    @Tag("AC-24")
    @Tag("BR-8")
    void anInvalidFileIsStillLockedWhileLive() {
        // FEAT-005 BR-13: the lock comes before the file checks.
        Live l = live();
        assertProblem(
                upload(l.token(), l.id(), "not a spreadsheet".getBytes(), "players.xlsx", BulkUploadTestHelper.XLSX_MIME),
                409,
                "AUCTION_LOCKED");
    }

    // ---------------------------------------------------------------- player cap while LIVE (doubt 8)

    @Test
    @Tag("BR-8")
    @Tag("EDGE")
    void playerCapStillAppliesWhileLive() {
        TestUser a = freshAuctioneer();
        String auctionId = createAuctionId(a.accessToken(), auctionBodyFor(2, 2));
        fill(a, auctionId, 2, 0);
        long job = submit(a.accessToken(), auctionId, validFile(1_000));
        assertThat((String) awaitFinished(a.accessToken(), auctionId, job, 180_000).path("status"))
                .isEqualTo("COMPLETED");
        start(a.accessToken(), auctionId).then().statusCode(200);

        Response r = postPlayer(a.accessToken(), auctionId, validPlayerWithoutPhone("Extra", null, "BATSMAN", 1_000L));
        assertProblem(r, 409, "PLAYER_LIMIT_REACHED");
        assertThat(((Number) r.path("currentPlayers")).intValue()).isEqualTo(1_000);
        assertThat(((Number) r.path("maxPlayers")).intValue()).isEqualTo(1_000);
    }
}
