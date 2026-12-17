package com.cricketauction.functional;

import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.currentPriceOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.leadingTeamIdOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.lotVersionOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-023 AC-7 &amp; AC-10: an expired access token returns 401 UNAUTHENTICATED on {@code POST /lots/current/bids}
 * and {@code POST /lots/current/sold}, leaving the open lot untouched.
 */
@Tag("FEAT-023")
class FEAT023ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-7")
    @Tag("AC-10")
    void expiredTokenReturns401OnBidsAndSoldWhilePublicLiveStateStillReturnsOpenLot() {
        LiveFixture f = standardLiveFixture();
        Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(open);
        bid(f.owner(0).accessToken(), f.id(), lotId, 0L, 1_000L).then().statusCode(200);

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3_000);

        assertProblem(bid(f.owner(1).accessToken(), f.id(), lotId, 1L, 1_500L), 401, "UNAUTHENTICATED");
        assertProblem(sold(f.token(), f.id(), lotId, 1L), 401, "UNAUTHENTICATED");

        // Public anonymous GET /live/state still shows the open lot untouched
        Map<String, Object> publicState =
                stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response());
        assertThat(lotIdOf(publicState)).isEqualTo(lotId);
        assertThat(lotVersionOf(publicState)).isEqualTo(1L);
        assertThat(currentPriceOf(publicState)).isEqualTo(1_000L);
        assertThat(leadingTeamIdOf(publicState)).isEqualTo(f.team(0));
    }
}
