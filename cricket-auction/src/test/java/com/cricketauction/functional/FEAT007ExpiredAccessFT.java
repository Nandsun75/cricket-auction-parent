package com.cricketauction.functional;

import static com.cricketauction.functional.LiveLotTestHelper.assertOpenLotBeforeBids;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-007 AC-9 &amp; AC-14: an expired access token returns 401 UNAUTHENTICATED on {@code POST /lots},
 * {@code POST /lots/current/unsold}, and {@code GET /live/state}, while unauthenticated public
 * {@code GET /live/state} still returns 200 with the open lot.
 */
@Tag("FEAT-007")
class FEAT007ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-9")
    @Tag("AC-14")
    void expiredTokenReturns401OnLotEndpointsAndLiveStateWhilePublicLiveStateStillSucceeds() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> openState = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(openState);

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3_000);

        assertProblem(putUp(f.token(), f.id()), 401, "UNAUTHENTICATED");
        assertProblem(unsold(f.token(), f.id(), lotId, 0L), 401, "UNAUTHENTICATED");
        assertProblem(getLiveState(f.token(), f.id()), 401, "UNAUTHENTICATED");

        // Public anonymous GET /live/state still returns 200 with the open lot untouched
        Map<String, Object> publicState =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertOpenLotBeforeBids(
                publicState, 1_000L, List.of(1_000L, 1_500L, 2_500L), 500L, f, 13_000L, true, 6, 1, 0, 0);
    }
}
