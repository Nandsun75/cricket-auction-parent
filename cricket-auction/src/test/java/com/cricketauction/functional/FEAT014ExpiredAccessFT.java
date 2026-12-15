package com.cricketauction.functional;

import static com.cricketauction.functional.PlayerTestHelper.validPng;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.TeamLogoTestHelper.assertProblem;
import static com.cricketauction.functional.TeamLogoTestHelper.assertStoredLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.getLogo;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-014 AC-7 & BR-1: an expired access token returns 401 UNAUTHENTICATED on both PUT and GET
 * for team logos, while unauthenticated public GET still returns 200 with the stored logo bytes.
 */
@Tag("FEAT-014")
class FEAT014ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-7")
    void expiredTokenReturns401OnLogoUploadAndReadWhilePublicGetStillSucceeds() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", "Reddy");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Chennai Chargers", o2.phone());

        byte[] jpeg = validSmallJpeg();
        putLogo(a.accessToken(), auctionId, t1, jpeg, "hawks.jpg", "image/jpeg")
                .then()
                .statusCode(200)
                .body("version", equalTo(0));

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3_000);

        // Expired token on upload -> 401 UNAUTHENTICATED
        assertProblem(
                putLogo(a.accessToken(), auctionId, t1, validPng(), "hawks.png", "image/png"),
                401,
                "UNAUTHENTICATED");

        // Expired token on public GET (both with logo and without logo) -> 401 UNAUTHENTICATED
        assertProblem(getLogo(a.accessToken(), auctionId, t1), 401, "UNAUTHENTICATED");
        assertProblem(getLogo(a.accessToken(), auctionId, t2), 401, "UNAUTHENTICATED");

        // Public GET without a token still returns 200 with the original JPEG
        assertStoredLogo(auctionId, t1, "image/jpeg", jpeg);
        assertProblem(getLogo(auctionId, t2), 404, "LOGO_NOT_FOUND");
    }
}
