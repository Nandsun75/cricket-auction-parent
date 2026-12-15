package com.cricketauction.functional;

import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSseProblem;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.LiveStreamTestHelper.openStreamRaw;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import com.cricketauction.functional.LiveStreamTestHelper.SseEvent;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-018 AC-11 (and BR-1): an expired access token returns 401 {@code UNAUTHENTICATED} as
 * {@code application/problem+json} on {@code GET /api/v1/auctions/{id}/live} (even with
 * {@code Accept: text/event-stream}) and on {@code GET /api/v1/auctions/{id}/live/state}, while
 * an anonymous stream on the same auction still succeeds with 200 {@code text/event-stream}.
 */
@Tag("FEAT-018")
class FEAT018ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-1")
    void expiredTokenReturns401ProblemJsonOnLiveStreamWhileAnonymousStreamStillSucceeds() throws Exception {
        LiveFixture f = standardLiveFixture();

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3_000);

        String reqId = "ft-feat018-expired-live";
        try (SseConnection expired =
                openStreamRaw(port, f.id(), "Bearer " + f.token(), "text/event-stream", reqId, null)) {
            assertSseProblem(expired, 401, "UNAUTHENTICATED", reqId);
        }

        assertProblem(getLiveState(f.token(), f.id()), 401, "UNAUTHENTICATED");

        // Anonymous public stream still opens cleanly with 200 text/event-stream and valid snapshot
        try (SseConnection anon = openStream(port, f.id())) {
            assertStreamOpened(anon);
            SseEvent snap = anon.nextEvent();
            Map<String, Object> data = assertSnapshotEvent(snap, "LIVE");
            assertNoOpenLotState(data, "LIVE", f, 7, 0, 0, 0);
        }
    }
}
