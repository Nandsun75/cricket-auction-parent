package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.player.PlayerStatusCounts;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * FEAT-026: viewer count in the SSE snapshot and the {@code viewers} event sent on the tick only when the
 * auction's open stream count changed since the count last sent (BR-1..BR-4, AC-2..AC-5).
 */
class LiveSseViewersTest {

    private static final long AUCTION_ID = 10L;
    private static final long OTHER_AUCTION_ID = 20L;
    private static final Pattern VIEWERS_EVENT = Pattern.compile("event:viewers\\ndata: ?\\{\"count\":(\\d+)}\\n\\n");

    private LiveSseHub hub;
    private MockMvc mvc;

    /** Opens a stream the way {@link LiveSseService#subscribe} does: acquire, snapshot with the count, register. */
    @RestController
    class StreamController {
        @GetMapping("/live/{auctionId}")
        SseEmitter open(@PathVariable long auctionId) {
            LiveSseHub.SseSession session = hub.acquireSession(auctionId);
            LiveStateResponse snapshot = new LiveStateResponse(
                    0L, AuctionStatus.LIVE, null, List.of(), new PlayerStatusCounts(0, 0, 0, 0),
                    hub.auctionConnections(auctionId));
            hub.sendSnapshotAndRegister(session, snapshot, true);
            sessions.add(session);
            return session.emitter();
        }
    }

    private final List<LiveSseHub.SseSession> sessions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        // No @PostConstruct: ticks run only when the test calls tick().
        hub = new LiveSseHub(new LiveSseProperties(Duration.ofMinutes(10), 0, 0));
        mvc = MockMvcBuilders.standaloneSetup(new StreamController()).build();
    }

    @AfterEach
    void tearDown() {
        hub.destroy();
    }

    @Test
    void viewersIntervalIs5sOrTheHeartbeatWhenShorter() {
        assertThat(new LiveSseProperties(null, 0, 0).viewersInterval()).isEqualTo(Duration.ofSeconds(5));
        assertThat(new LiveSseProperties(Duration.ofSeconds(15), 0, 0).viewersInterval())
                .isEqualTo(Duration.ofSeconds(5));
        assertThat(new LiveSseProperties(Duration.ofSeconds(1), 0, 0).viewersInterval())
                .isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void loneViewerSeesOneInSnapshotAndGetsNoViewersEvent() throws Exception {
        MockHttpServletResponse first = open(AUCTION_ID);

        assertThat(snapshotViewers(first)).isEqualTo(1);
        hub.tick();
        hub.tick();
        assertThat(viewerCounts(first)).isEmpty();
    }

    @Test
    void newViewerSnapshotCountsItselfAndAllViewersGetTheNewCountOnTheNextTickOnlyOnce() throws Exception {
        MockHttpServletResponse v1 = open(AUCTION_ID);
        MockHttpServletResponse v2 = open(AUCTION_ID);
        hub.tick();
        MockHttpServletResponse v3 = open(AUCTION_ID);
        open(OTHER_AUCTION_ID);

        // AC-2: the third viewer's snapshot shows 3; another auction's stream does not count.
        assertThat(snapshotViewers(v3)).isEqualTo(3);
        assertThat(hub.auctionConnections(AUCTION_ID)).isEqualTo(3);

        MockHttpServletResponse v4 = open(AUCTION_ID);
        assertThat(snapshotViewers(v4)).isEqualTo(4);

        // AC-3: on the next tick every viewer of the auction receives the new count.
        hub.tick();
        assertThat(viewerCounts(v1)).containsExactly(2, 4);
        assertThat(viewerCounts(v2)).containsExactly(2, 4);
        assertThat(viewerCounts(v3)).containsExactly(4);
        assertThat(viewerCounts(v4)).containsExactly(4);

        // AC-4: unchanged count -> no event on later ticks.
        hub.tick();
        hub.tick();
        assertThat(viewerCounts(v1)).containsExactly(2, 4);
        assertThat(viewerCounts(v4)).containsExactly(4);
    }

    @Test
    void disconnectSendsTheLowerCountToTheOthersOnTheNextTick() throws Exception {
        MockHttpServletResponse v1 = open(AUCTION_ID);
        MockHttpServletResponse v2 = open(AUCTION_ID);
        MockHttpServletResponse v3 = open(AUCTION_ID);
        hub.tick();
        assertThat(viewerCounts(v1)).containsExactly(3);

        sessions.get(2).releaseSlot();
        assertThat(hub.auctionConnections(AUCTION_ID)).isEqualTo(2);

        // AC-5
        hub.tick();
        assertThat(viewerCounts(v1)).containsExactly(3, 2);
        assertThat(viewerCounts(v2)).containsExactly(3, 2);
        assertThat(viewerCounts(v3)).containsExactly(3);
    }

    @Test
    void joinAndLeaveWithinOneTickSendsNothingAndCountNeverGoesNegative() throws Exception {
        MockHttpServletResponse v1 = open(AUCTION_ID);
        open(AUCTION_ID);
        sessions.get(1).releaseSlot();
        sessions.get(1).releaseSlot();

        hub.tick();
        assertThat(viewerCounts(v1)).isEmpty();
        assertThat(hub.auctionConnections(AUCTION_ID)).isEqualTo(1);

        sessions.getFirst().releaseSlot();
        hub.tick();
        assertThat(hub.auctionConnections(AUCTION_ID)).isZero();
    }

    @Test
    void afterEveryoneLeftTheNextLoneViewerGetsNoRedundantEvent() throws Exception {
        open(AUCTION_ID);
        open(AUCTION_ID);
        hub.tick();
        sessions.get(0).releaseSlot();
        sessions.get(1).releaseSlot();
        hub.tick();

        MockHttpServletResponse again = open(AUCTION_ID);
        assertThat(snapshotViewers(again)).isEqualTo(1);
        hub.tick();
        assertThat(viewerCounts(again)).isEmpty();
    }

    @Test
    void closedStreamIsNoticedByTheTickHeartbeatAndTheLowerCountIsSentInTheSameTick() throws Exception {
        MockHttpServletResponse v1 = open(AUCTION_ID);
        MockHttpServletResponse v2 = open(AUCTION_ID);
        MockHttpServletResponse v3 = open(AUCTION_ID);
        hub.tick();
        assertThat(viewerCounts(v1)).containsExactly(3);

        // The client went away: the next write to its stream fails.
        sessions.get(2).emitter().complete();

        hub.tick();
        assertThat(hub.auctionConnections(AUCTION_ID)).isEqualTo(2);
        assertThat(viewerCounts(v1)).containsExactly(3, 2);
        assertThat(viewerCounts(v2)).containsExactly(3, 2);
        assertThat(viewerCounts(v3)).containsExactly(3);
        assertThat(v1.getContentAsString()).contains(":heartbeat");
    }

    @Test
    void snapshotOnlyStreamOfACompletedAuctionFreesItsSlotAtOnce() {
        LiveSseHub.SseSession session = hub.acquireSession(AUCTION_ID);
        assertThat(hub.auctionConnections(AUCTION_ID)).isEqualTo(1);

        hub.sendSnapshotAndRegister(session, new LiveStateResponse(
                0L, AuctionStatus.COMPLETED, null, List.of(), new PlayerStatusCounts(0, 0, 0, 0), 1), false);

        assertThat(hub.auctionConnections(AUCTION_ID)).isZero();
        assertThat(hub.totalConnections()).isZero();
    }

    private MockHttpServletResponse open(long auctionId) throws Exception {
        return mvc.perform(get("/live/" + auctionId))
                .andExpect(request().asyncStarted())
                .andReturn()
                .getResponse();
    }

    private static int snapshotViewers(MockHttpServletResponse response) throws Exception {
        Matcher m = Pattern.compile("event:snapshot\\ndata: ?\\{.*\"viewers\":(\\d+)}\\n\\n")
                .matcher(response.getContentAsString());
        assertThat(m.find()).as("snapshot frame in %s", response.getContentAsString()).isTrue();
        return Integer.parseInt(m.group(1));
    }

    private static List<Integer> viewerCounts(MockHttpServletResponse response) throws Exception {
        Matcher m = VIEWERS_EVENT.matcher(response.getContentAsString());
        List<Integer> counts = new ArrayList<>();
        while (m.find()) {
            counts.add(Integer.parseInt(m.group(1)));
        }
        return counts;
    }
}
