package com.cricketauction.functional;

import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.viewersOf;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared HTTP-only helpers for FEAT-026 (Live viewer count). Owned by the functional-tester agent; never imports
 * application classes.
 *
 * <p>Timing: BR-3 sends {@code viewers} on the heartbeat tick, every 5 s. A change made now is therefore sent at
 * the next tick, at most 5 s later; {@link #ONE_TICK} adds 2 s for scheduling and delivery. A closed stream is
 * only noticed by the server when it next writes to it, so a disconnect is given {@link #DISCONNECT_BOUND}
 * (three ticks plus the margin) before it must show.
 */
final class ViewerCountTestHelper {

    static final Duration TICK = Duration.ofSeconds(5);
    static final Duration ONE_TICK = Duration.ofSeconds(7);
    /** Long enough for one full tick to pass, so a pending count change has been sent before the test acts. */
    static final Duration SETTLE = Duration.ofMillis(6_500);
    static final Duration DISCONNECT_BOUND = Duration.ofSeconds(17);

    private ViewerCountTestHelper() {}

    /** {@code viewers} from {@code GET /auctions/{id}/live/state} (public, no token). */
    static int stateViewers(String auctionId) {
        return viewersOf(stateMap(getLiveState(null, auctionId).then().statusCode(200).extract().response()));
    }

    /**
     * Polls {@code GET /live/state} until {@code viewers} equals {@code expected}; every value seen on the way must
     * be &gt;= 0 (BR-4). Fails with the values seen if {@code expected} is not reached within {@code timeout}.
     */
    static void awaitStateViewers(String auctionId, int expected, Duration timeout) {
        List<Integer> seen = new ArrayList<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            int viewers = stateViewers(auctionId);
            seen.add(viewers);
            assertThat(viewers).as("viewers on GET /live/state (BR-4: never negative); seen %s", seen)
                    .isGreaterThanOrEqualTo(0);
            if (viewers == expected) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("GET /live/state viewers did not reach " + expected + " within " + timeout
                        + "; values seen: " + seen);
            }
            FunctionalTestSupport.sleepMillis(250);
        }
    }

    /** Lets one full tick pass, then drops the {@code viewers} events received so far on every stream. */
    static void settle(SseConnection... streams) {
        FunctionalTestSupport.sleepMillis(SETTLE.toMillis());
        for (SseConnection stream : streams) {
            stream.drainViewersEvents();
        }
    }

    static void closeAll(List<SseConnection> streams) {
        for (SseConnection stream : streams) {
            if (stream != null) {
                stream.close();
            }
        }
    }
}
