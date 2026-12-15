package com.cricketauction.functional;

import static com.cricketauction.functional.FEAT019MakePlayerAvailableFT.makeAvailable;
import static com.cricketauction.functional.FEAT019MakePlayerAvailableFT.putUpAndMarkUnsold;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-019 AC-6 &amp; BR-1: an expired access token returns 401 {@code UNAUTHENTICATED} on
 * {@code POST /api/v1/auctions/{id}/players/{playerId}/make-available} and leaves the UNSOLD player unchanged.
 */
@Tag("FEAT-019")
class FEAT019ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "4s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void expiredTokenReturns401UnauthenticatedAndLeavesUnsoldPlayerUnchanged() {
        LiveFixture f = standardLiveFixture();
        long p = putUpAndMarkUnsold(f);

        // Deterministically expired 5 s after issue when ttl = 4 s and clock-skew = 0 s
        sleepMillis(5_000);

        assertProblem(makeAvailable(f.token(), f.id(), p), 401, "UNAUTHENTICATED");

        // Public live state confirms P is still UNSOLD
        assertNoOpenLotState(
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response()),
                "LIVE",
                f,
                6,
                0,
                0,
                1);
    }
}
