package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static com.cricketauction.functional.CompleteAuctionTestHelper.assertCompletedShape;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.body;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.deletePlayer;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPhoto;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.StartAuctionTestHelper.view;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.assertStoredLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.getLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-010 AC-8..AC-12, AC-16, AC-17 and BR-7 (COMPLETED column of the Edit matrix): auction, team, team logo,
 * owner accept/reject, player and bulk upload writes are locked (409 AUCTION_LOCKED / AUCTION_NOT_STARTABLE);
 * ownership is checked before state (403 NOT_AUCTION_OWNER / NOT_TEAM_OWNER); public reads remain 200 without
 * player phone numbers.
 */
@Tag("FEAT-010")
class FEAT010CompletedLocksFT extends FunctionalTestBase {

    private record CompletedWithMedia(
            Fixture f, byte[] p1Photo, String p1Phone, byte[] t1Logo, String t1LogoUrl) {}

    /** Builds a COMPLETED auction where T1 has a PNG logo (T2 none) and P1 has a phone number and a JPEG photo. */
    private static CompletedWithMedia completedWithMedia() {
        TestUser a = freshAuctioneer();
        Map<String, Object> createBody = auctionBody(2, 2, 1);
        String auctionId = createAuctionId(a.accessToken(), createBody);
        Setup setup = fill(a, auctionId, 2, 0);

        byte[] t1Logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(a.accessToken(), auctionId, setup.team(0), t1Logo, "t1.png", "image/png").then().statusCode(200);
        String t1LogoUrl = getTeam(a.accessToken(), auctionId, setup.team(0)).path("logoUrl");

        String p1Phone = freshPhone();
        Map<String, Object> p1Body = validPlayerWithoutPhone("Rohit" + letters(3), "Sharma", "BATSMAN", 2_000L);
        p1Body.put("phone", p1Phone);
        long p1 = createPlayerId(a.accessToken(), auctionId, p1Body);
        long p2 = createPlayerId(
                a.accessToken(), auctionId, validPlayerWithoutPhone("Jasprit" + letters(3), "Bumrah", "BOWLER", null));
        long p3 = createPlayerId(
                a.accessToken(),
                auctionId,
                validPlayerWithoutPhone("Hardik" + letters(3), "Pandya", "ALL_ROUNDER", null));
        long p4 = createPlayerId(
                a.accessToken(),
                auctionId,
                validPlayerWithoutPhone("Rishabh" + letters(3), "Pant", "WICKET_KEEPER", null));

        byte[] p1Photo = validSmallJpeg();
        putPhoto(a.accessToken(), auctionId, p1, p1Photo, "p1.jpg", "image/jpeg").then().statusCode(200);

        start(a.accessToken(), auctionId).then().statusCode(200);
        complete(a.accessToken(), auctionId).then().statusCode(200);

        Fixture f = new Fixture(setup, createBody, List.of(p1, p2, p3, p4));
        return new CompletedWithMedia(f, p1Photo, p1Phone, t1Logo, t1LogoUrl);
    }

    private static Map<String, Object> withName(Map<String, Object> base, String name) {
        Map<String, Object> copy = new LinkedHashMap<>(base);
        copy.put("name", name);
        return copy;
    }

    private static List<Map<String, Object>> teams(Fixture f) {
        Response res = listTeams(f.token(), f.id());
        res.then().statusCode(200);
        return res.path("$");
    }

    private static Map<String, Object> auctionView(Fixture f) {
        return view(f.token(), f.id()).path("$");
    }

    // ---------------------------------------------------------------- AC-8 Auction locks

    @Test
    @Tag("AC-8")
    @Tag("BR-7")
    void completedAuctionSettingsDeleteAndStartAreLocked() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        long v = f.version();
        Map<String, Object> before = auctionView(f);

        assertProblem(
                putAuction(f.token(), f.id(), editBody(withName(f.createBody(), "Renamed After Complete"), v)),
                409,
                "AUCTION_LOCKED");
        assertProblem(putAuction(f.token(), f.id(), editBody(f.createBody(), v)), 409, "AUCTION_LOCKED");
        assertProblem(deleteAuction(f.token(), f.id()), 409, "AUCTION_LOCKED");
        assertProblem(start(f.token(), f.id()), 409, "AUCTION_NOT_STARTABLE");

        // Validation still comes before the lock; lock comes before stale-version check
        assertProblem(putAuction(f.token(), f.id(), editBody(withName(f.createBody(), ""), v)), 400, "VALIDATION_FAILED");
        assertProblem(putAuction(f.token(), f.id(), editBody(f.createBody(), v - 1)), 409, "AUCTION_LOCKED");

        assertThat(auctionView(f)).isEqualTo(before);
        assertThat(before.get("status")).isEqualTo("COMPLETED");
    }

    // ---------------------------------------------------------------- AC-9 Team locks

    @Test
    @Tag("AC-9")
    @Tag("BR-7")
    void teamAddRenameOwnerChangeAndDeleteAreLockedOnCompletedAuction() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        List<Map<String, Object>> before = teams(f);
        long t1 = f.team(0);
        long t2 = f.team(1);
        Response t1View = getTeam(f.token(), f.id(), t1);
        String t1Name = t1View.path("name");
        long t1Version = ((Number) t1View.path("version")).longValue();

        assertProblem(
                postTeam(f.token(), f.id(), teamBody("Late Squad", freshOwner().phone())), 409, "AUCTION_LOCKED");
        assertProblem(
                putTeam(f.token(), f.id(), t1, editTeamBody("Renamed " + t1Name, f.owner(0).phone(), t1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(
                putTeam(f.token(), f.id(), t1, editTeamBody(t1Name, freshOwner().phone(), t1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(deleteTeam(f.token(), f.id(), t2), 409, "AUCTION_LOCKED");

        assertThat(teams(f)).isEqualTo(before);
    }

    // ---------------------------------------------------------------- AC-10 Player locks

    @Test
    @Tag("AC-10")
    @Tag("BR-7")
    void playerAddEditPhotoDeleteAndBulkUploadAreLockedOnCompletedAuction() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        long p1 = f.player(0);
        List<Map<String, Object>> beforePlayers = players(f.token(), f.id());
        Response p1View = getPlayer(f.token(), f.id(), p1);
        long p1Version = ((Number) p1View.path("version")).longValue();

        assertProblem(
                postPlayer(f.token(), f.id(), validPlayerWithoutPhone("LatePlayer", null, "BATSMAN", 2_000L)),
                409,
                "AUCTION_LOCKED");
        assertProblem(
                putPlayer(
                        f.token(),
                        f.id(),
                        p1,
                        editPlayerBody(validPlayerWithoutPhone("Edited", "Sharma", "BATSMAN", 5_000L), p1Version)),
                409,
                "AUCTION_LOCKED");
        assertProblem(
                putPhoto(f.token(), f.id(), p1, validSmallJpeg(), "new.jpg", "image/jpeg"), 409, "AUCTION_LOCKED");
        assertProblem(deletePlayer(f.token(), f.id(), p1), 409, "AUCTION_LOCKED");

        Response bulk = upload(f.token(), f.id(), validFile(2));
        assertProblem(bulk, 409, "AUCTION_LOCKED");
        assertThat((Object) bulk.path("jobId")).isNull();

        assertThat(players(f.token(), f.id())).isEqualTo(beforePlayers);
        Response storedPhoto = getPhoto(f.id(), p1);
        storedPhoto.then().statusCode(200).contentType("image/jpeg");
        assertThat(storedPhoto.asByteArray()).isEqualTo(c.p1Photo());
    }

    // ---------------------------------------------------------------- AC-11 Non-owner first

    @Test
    @Tag("AC-11")
    @Tag("BR-7")
    void nonOwnerGetsNotAuctionOwnerBeforeLockOnCompletedAuction() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        TestUser b = registerUserAccount("Bala", "Iyer");
        long v = f.version();
        long t1 = f.team(0);
        long t2 = f.team(1);
        long p1 = f.player(0);
        long t1Version = ((Number) getTeam(f.token(), f.id(), t1).path("version")).longValue();
        long p1Version = ((Number) getPlayer(f.token(), f.id(), p1).path("version")).longValue();

        Map<String, Object> auctionBefore = auctionView(f);
        List<Map<String, Object>> teamsBefore = teams(f);
        List<Map<String, Object>> playersBefore = players(f.token(), f.id());

        // Auction writes
        assertProblem(putAuction(b.accessToken(), f.id(), editBody(f.createBody(), v)), 403, "NOT_AUCTION_OWNER");
        assertProblem(deleteAuction(b.accessToken(), f.id()), 403, "NOT_AUCTION_OWNER");
        assertProblem(start(b.accessToken(), f.id()), 403, "NOT_AUCTION_OWNER");

        // Team writes
        assertProblem(
                postTeam(b.accessToken(), f.id(), teamBody("Bala XI", freshOwner().phone())), 403, "NOT_AUCTION_OWNER");
        assertProblem(
                putTeam(b.accessToken(), f.id(), t1, editTeamBody("Bala Rename", f.owner(0).phone(), t1Version)),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(deleteTeam(b.accessToken(), f.id(), t2), 403, "NOT_AUCTION_OWNER");
        assertProblem(
                putLogo(b.accessToken(), f.id(), t1, validPngOfExactSize(SAMPLE_PNG_BYTES + 10), "b.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");

        // Player writes
        assertProblem(
                postPlayer(b.accessToken(), f.id(), validPlayerWithoutPhone("BalaPlayer", null, "BATSMAN", 1_000L)),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putPlayer(
                        b.accessToken(),
                        f.id(),
                        p1,
                        editPlayerBody(validPlayerWithoutPhone("BalaEdit", null, "BATSMAN", 2_000L), p1Version)),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putPhoto(b.accessToken(), f.id(), p1, validSmallJpeg(), "b.jpg", "image/jpeg"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(deletePlayer(b.accessToken(), f.id(), p1), 403, "NOT_AUCTION_OWNER");
        assertProblem(upload(b.accessToken(), f.id(), validFile(2)), 403, "NOT_AUCTION_OWNER");

        assertThat(auctionView(f)).isEqualTo(auctionBefore);
        assertThat(teams(f)).isEqualTo(teamsBefore);
        assertThat(players(f.token(), f.id())).isEqualTo(playersBefore);
    }

    // ---------------------------------------------------------------- AC-12 Public reads

    @Test
    @Tag("AC-12")
    @Tag("BR-7")
    void publicReadsStay200AfterCompletionWithoutPlayerPhone() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        long t1 = f.team(0);
        long p1 = f.player(0);

        // Anonymous GET auction
        Response anonAuction = getAuction(f.id());
        anonAuction.then().statusCode(200);
        assertCompletedShape(body(anonAuction), false);

        // Anonymous GET teams and single team
        Response anonTeams = listTeams(f.id());
        anonTeams.then().statusCode(200);
        assertThat((List<?>) anonTeams.path("$")).hasSize(2);

        Response anonTeam = getTeam(f.id(), t1);
        anonTeam.then().statusCode(200);
        assertThat(((Number) anonTeam.path("id")).longValue()).isEqualTo(t1);

        // Anonymous GET players (all UNSOLD, no phone key)
        Response anonPlayers = listPlayers(f.id());
        anonPlayers.then().statusCode(200);
        List<Map<String, Object>> playerItems = anonPlayers.path("$");
        assertThat(playerItems).hasSize(4);
        for (Map<String, Object> item : playerItems) {
            assertThat(item.get("status")).isEqualTo("UNSOLD");
            assertThat(item).doesNotContainKey("phone");
        }

        // Anonymous GET single player (no phone key)
        Response anonPlayer = getPlayer(f.id(), p1);
        anonPlayer.then().statusCode(200);
        Map<String, Object> anonPlayerBody = anonPlayer.path("$");
        assertThat(anonPlayerBody.get("status")).isEqualTo("UNSOLD");
        assertThat(anonPlayerBody).doesNotContainKey("phone");

        // Owner still sees phone on single player read
        Response ownerPlayer = getPlayer(f.token(), f.id(), p1);
        ownerPlayer.then().statusCode(200);
        assertThat((String) ownerPlayer.path("phone")).isEqualTo(c.p1Phone());

        // Anonymous GET player photo
        Response anonPhoto = getPhoto(f.id(), p1);
        anonPhoto.then().statusCode(200).contentType("image/jpeg");
        assertThat(anonPhoto.asByteArray()).isEqualTo(c.p1Photo());
    }

    // ---------------------------------------------------------------- AC-16 Team logo

    @Test
    @Tag("AC-16")
    @Tag("BR-7")
    void teamLogoUploadIsLockedAndGetLogoRemainsPublicOnCompletedAuction() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        byte[] replacement = validPngOfExactSize(SAMPLE_PNG_BYTES + 16);

        // Owner cannot replace T1's logo or add one to T2
        assertProblem(
                putLogo(f.token(), f.id(), f.team(0), replacement, "replace.png", "image/png"), 409, "AUCTION_LOCKED");
        assertProblem(
                putLogo(f.token(), f.id(), f.team(1), replacement, "add.png", "image/png"), 409, "AUCTION_LOCKED");

        // Team owner O1 also gets 403 NOT_AUCTION_OWNER before lock
        assertProblem(
                putLogo(f.owner(0).accessToken(), f.id(), f.team(0), replacement, "o1.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");

        // Invalid file type still returns 400 LOGO_INVALID_TYPE before the lock (FEAT-014 check order)
        assertProblem(
                putLogo(f.token(), f.id(), f.team(1), samplePdf(), "logo.pdf", "application/pdf"),
                400,
                "LOGO_INVALID_TYPE");

        // Stored logo on T1 is still served publicly (200) and unchanged; T2 still has none (404)
        assertThat((String) getTeam(f.token(), f.id(), f.team(0)).path("logoUrl")).isEqualTo(c.t1LogoUrl());
        assertThat((Object) getTeam(f.token(), f.id(), f.team(1)).path("logoUrl")).isNull();
        assertStoredLogo(f.id(), f.team(0), "image/png", c.t1Logo());
        assertProblem(getLogo(f.id(), f.team(1)), 404, "LOGO_NOT_FOUND");
    }

    // ---------------------------------------------------------------- AC-17 Owners frozen

    @Test
    @Tag("AC-17")
    @Tag("BR-7")
    void teamOwnerAcceptAndRejectAreLockedAndNonTeamOwnerGets403First() {
        CompletedWithMedia c = completedWithMedia();
        Fixture f = c.f();
        long t1 = f.team(0);
        TestUser o1 = f.owner(0);
        TestUser o2 = f.owner(1);
        TestUser b = registerUserAccount("Bala", "Iyer");
        long t1VersionBefore = ((Number) getTeam(f.token(), f.id(), t1).path("version")).longValue();

        // O1 (team owner of T1) gets 409 AUCTION_LOCKED on accept and reject
        assertProblem(accept(o1.accessToken(), f.id(), t1), 409, "AUCTION_LOCKED");
        assertProblem(reject(o1.accessToken(), f.id(), t1), 409, "AUCTION_LOCKED");

        // Non-team-owners (B, auctioneer A, O2) get 403 NOT_TEAM_OWNER before 409 AUCTION_LOCKED
        for (TestUser nonTeamOwner : new TestUser[] {b, f.a(), o2}) {
            assertProblem(accept(nonTeamOwner.accessToken(), f.id(), t1), 403, "NOT_TEAM_OWNER");
            assertProblem(reject(nonTeamOwner.accessToken(), f.id(), t1), 403, "NOT_TEAM_OWNER");
        }

        // T1 stays ACCEPTED and unchanged
        Response after = getTeam(f.token(), f.id(), t1);
        after.then().statusCode(200);
        assertThat((String) after.path("owner.status")).isEqualTo("ACCEPTED");
        assertThat(((Number) after.path("version")).longValue()).isEqualTo(t1VersionBefore);
    }
}
