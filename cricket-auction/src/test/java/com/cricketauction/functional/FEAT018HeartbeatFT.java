package com.cricketauction.functional;

import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveStreamTestHelper.assertLotOpenedEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import com.cricketauction.functional.LiveStreamTestHelper.SseEvent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * FEAT-018 AC-8 (and BR-5): with {@code app.bidding.sse.heartbeat-interval=1s}, an idle SSE stream receives
 * at least 2 SSE heartbeat comment lines ({@code :} prefix) over ~3.5 s and stays open to receive subsequent events.
 */
@Tag("FEAT-018")
@TestPropertySource(properties = "app.bidding.sse.heartbeat-interval=1s")
class FEAT018HeartbeatFT extends FunctionalTestBase {

    @Test
    @Tag("AC-8")
    @Tag("BR-5")
    void idleLiveStreamReceivesAtLeastTwoHeartbeatCommentsAndStaysOpenForSubsequentEvents() throws Exception {
        LiveFixture f = standardLiveFixture();

        try (SseConnection stream = openStream(port, f.id())) {
            assertStreamOpened(stream);
            Map<String, Object> snapshot = assertSnapshotEvent(stream.nextEvent(), "LIVE");
            long seq0 = seqOf(snapshot);
            assertNoOpenLotState(snapshot, "LIVE", f, 7, 0, 0, 0);

            // Leave idle for 3.5 s with 1 s heartbeat interval -> at least 2 SSE comment lines (":" prefix)
            List<String> comments = stream.collectCommentsFor(Duration.ofMillis(3_500));
            assertThat(comments)
                    .as("heartbeat comments received during 3.5s idle window")
                    .hasSizeGreaterThanOrEqualTo(2)
                    .allSatisfy(line -> assertThat(line).startsWith(":"));

            // Stream stayed open and still receives subsequent live events
            Map<String, Object> openedHttp =
                    stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            SseEvent lotOpenedEv = stream.nextEvent();
            Map<String, Object> lotOpenedData = assertLotOpenedEvent(lotOpenedEv, seq0 + 1);
            assertThat(lotOf(lotOpenedData)).isEqualTo(lotOf(openedHttp));
        }
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-5")
    @Tag("EDGE")
    void idleDraftStreamReceivesHeartbeatCommentsAndStaysOpen() throws Exception {
        LiveFixture f = standardDraftFixture();

        try (SseConnection stream = openStream(port, f.id())) {
            assertStreamOpened(stream);
            Map<String, Object> snapshot = assertSnapshotEvent(stream.nextEvent(), "DRAFT");
            assertThat(seqOf(snapshot)).isEqualTo(0L);

            List<String> comments = stream.collectCommentsFor(Duration.ofMillis(3_200));
            assertThat(comments)
                    .as("heartbeat comments received on idle DRAFT stream")
                    .hasSizeGreaterThanOrEqualTo(2)
                    .allSatisfy(line -> assertThat(line).startsWith(":"));
        }
    }
}
