package com.cricketauction.functional;

import static com.cricketauction.functional.PlayerTestHelper.samplePdf;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.eligible;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamLogoTestHelper.SAMPLE_PNG_BYTES;
import static com.cricketauction.functional.TeamLogoTestHelper.assertStoredLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.getLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-008 AC-26 (team logo while LIVE, from FEAT-014 AC-10 and AC-13): the auctioneer's logo upload for a team with
 * or without a logo → 409 AUCTION_LOCKED and nothing changes; the stored logo is still served; another user or the
 * team's owner → 403 NOT_AUCTION_OWNER (ownership before state).
 */
@Tag("FEAT-008")
class FEAT008TeamLogoFT extends FunctionalTestBase {

    private record LiveWithLogo(Setup s, byte[] t1Logo, String t1LogoUrl) {}

    /** T1 gets a PNG logo while DRAFT, T2 none; then the auction is started. */
    private static LiveWithLogo liveWithLogo() {
        Setup s = eligible();
        byte[] logo = validPngOfExactSize(SAMPLE_PNG_BYTES);
        putLogo(s.token(), s.auctionId(), s.team(0), logo, "t1.png", "image/png").then().statusCode(200);
        String logoUrl = getTeam(s.token(), s.auctionId(), s.team(0)).path("logoUrl");
        assertThat(logoUrl).isNotNull();
        start(s.token(), s.auctionId()).then().statusCode(200);
        return new LiveWithLogo(s, logo, logoUrl);
    }

    private static void assertLogosUnchanged(LiveWithLogo l) {
        Setup s = l.s();
        assertThat((String) getTeam(s.token(), s.auctionId(), s.team(0)).path("logoUrl")).isEqualTo(l.t1LogoUrl());
        assertThat((Object) getTeam(s.token(), s.auctionId(), s.team(1)).path("logoUrl")).isNull();
        assertStoredLogo(s.auctionId(), s.team(0), "image/png", l.t1Logo());
        assertProblem(getLogo(s.auctionId(), s.team(1)), 404, "LOGO_NOT_FOUND");
    }

    @Test
    @Tag("AC-26")
    void auctioneerCannotChangeOrAddALogoWhileLive() {
        LiveWithLogo l = liveWithLogo();
        Setup s = l.s();
        byte[] other = validPngOfExactSize(SAMPLE_PNG_BYTES + 10);

        assertProblem(putLogo(s.token(), s.auctionId(), s.team(0), other, "new.png", "image/png"), 409, "AUCTION_LOCKED");
        assertProblem(putLogo(s.token(), s.auctionId(), s.team(1), other, "new.png", "image/png"), 409, "AUCTION_LOCKED");

        assertLogosUnchanged(l);
    }

    @Test
    @Tag("AC-26")
    void anotherUserOrTheTeamOwnerGetsNotAuctionOwnerWhileLive() {
        LiveWithLogo l = liveWithLogo();
        Setup s = l.s();
        TestUser b = registerUserAccount("Bala", "Iyer");
        TestUser o1 = s.owner(0);
        byte[] other = validPngOfExactSize(SAMPLE_PNG_BYTES + 20);

        for (TestUser u : new TestUser[] {b, o1}) {
            for (int team = 0; team < 2; team++) {
                Response r = putLogo(u.accessToken(), s.auctionId(), s.team(team), other, "x.png", "image/png");
                assertProblem(r, 403, "NOT_AUCTION_OWNER");
            }
        }

        assertLogosUnchanged(l);
    }

    @Test
    @Tag("AC-26")
    @Tag("BR-8")
    void fileChecksStillComeBeforeTheLock() {
        // FEAT-014 check order: 400 LOGO_INVALID_TYPE comes before 409 AUCTION_LOCKED.
        LiveWithLogo l = liveWithLogo();
        Setup s = l.s();
        assertProblem(
                putLogo(s.token(), s.auctionId(), s.team(1), samplePdf(), "logo.pdf", "application/pdf"),
                400,
                "LOGO_INVALID_TYPE");
        assertLogosUnchanged(l);
    }
}
