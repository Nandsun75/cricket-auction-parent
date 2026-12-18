package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.LiveBiddingTestHelper.BID_ENTRY_KEYS;
import static com.cricketauction.functional.LiveBiddingTestHelper.PURSE_KEYS;
import static com.cricketauction.functional.LiveBiddingTestHelper.SALE_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.COUNTS_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.LIVE_STATE_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.LOT_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.LOT_PLAYER_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.TEAM_KEYS;
import static com.cricketauction.functional.LiveLotTestHelper.assertCounts;
import static com.cricketauction.functional.LiveLotTestHelper.assertValidUuid;
import static com.cricketauction.functional.LiveLotTestHelper.seqOf;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared HTTP-only SSE client and contract assertions for FEAT-018 (Live updates stream).
 * Owned by the functional-tester agent; never imports application classes.
 */
final class LiveStreamTestHelper {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    /** FEAT-026 SSE event name for the live viewer count. */
    static final String VIEWERS_EVENT = "viewers";

    static final List<String> LOT_OPENED_KEYS = List.of("seq", "lot", "teams", "counts");
    static final List<String> BID_EVENT_KEYS = List.of("seq", "bid", "lot", "teams", "counts");
    static final List<String> SOLD_EVENT_KEYS = List.of("seq", "sale", "purse", "teams", "counts");
    static final List<String> UNSOLD_EVENT_KEYS = List.of("seq", "playerId", "teams", "counts");
    static final List<String> AUCTION_COMPLETED_KEYS = List.of("seq", "auctionStatus", "completedAt", "counts");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private LiveStreamTestHelper() {}

    // ------------------------------------------------------------------ paths

    static String liveStreamPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/live";
    }

    // ------------------------------------------------------------------ SSE frames & client

    record SseEvent(String id, String event, String data) {
        Map<String, Object> json() {
            return parseJson(data);
        }
    }

    enum SseItemKind {
        EVENT,
        COMMENT,
        EOF,
        ERROR
    }

    record SseItem(SseItemKind kind, SseEvent event, String comment, Throwable error) {
        static SseItem ofEvent(SseEvent event) {
            return new SseItem(SseItemKind.EVENT, event, null, null);
        }

        static SseItem ofComment(String comment) {
            return new SseItem(SseItemKind.COMMENT, null, comment, null);
        }

        static SseItem ofEof() {
            return new SseItem(SseItemKind.EOF, null, null, null);
        }

        static SseItem ofError(Throwable error) {
            return new SseItem(SseItemKind.ERROR, null, null, error);
        }
    }

    /**
     * Lightweight, dedicated-socket SSE client built on JDK {@link HttpClient}.
     * Each instance uses its own HTTP/1.1 client so {@link #close()} reliably tears down the TCP socket.
     */
    static final class SseConnection implements AutoCloseable {

        private final HttpClient client;
        private final int statusCode;
        private final String contentType;
        private final HttpResponse<InputStream> response;
        private final InputStream bodyStream;
        private final String nonStreamBody;
        private final BlockingQueue<SseItem> queue = new LinkedBlockingQueue<>();
        /**
         * FEAT-026: {@code viewers} events arrive on the heartbeat tick whenever the viewer count changes, so they
         * interleave with the FEAT-018 events in a way tests cannot predict. They are kept apart here: the
         * methods above ({@link #nextEvent}, {@link #assertNoEventFor}, {@link #awaitEof}, ...) never see them, and
         * the {@code *Viewers*} methods read only them.
         */
        private final BlockingQueue<SseEvent> viewersQueue = new LinkedBlockingQueue<>();
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final Thread readerThread;

        private SseConnection(
                HttpClient client, HttpResponse<InputStream> response, boolean startReader) throws IOException {
            this.client = client;
            this.response = response;
            this.statusCode = response.statusCode();
            this.contentType = response.headers().firstValue("Content-Type").orElse("");
            this.bodyStream = response.body();

            if (startReader && statusCode == 200 && contentType.startsWith("text/event-stream")) {
                this.nonStreamBody = null;
                this.readerThread = Thread.ofVirtual()
                        .name("sse-reader-" + response.uri().getPath())
                        .start(this::readLoop);
            } else {
                byte[] bytes = bodyStream.readAllBytes();
                this.nonStreamBody = new String(bytes, StandardCharsets.UTF_8);
                bodyStream.close();
                this.readerThread = null;
                this.closed.set(true);
                this.client.shutdownNow();
            }
        }

        int statusCode() {
            return statusCode;
        }

        String contentType() {
            return contentType;
        }

        Optional<String> header(String name) {
            return response.headers().firstValue(name);
        }

        String nonStreamBody() {
            return nonStreamBody;
        }

        /** Waits for the next SSE event frame (skipping heartbeat comments). Fails on timeout, EOF, or stream error. */
        SseEvent nextEvent(Duration timeout) {
            long deadlineNanos = System.nanoTime() + timeout.toNanos();
            while (true) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    throw new AssertionError("Timed out after " + timeout + " waiting for SSE event");
                }
                SseItem item = pollItem(remainingNanos);
                if (item == null) {
                    throw new AssertionError("Timed out after " + timeout + " waiting for SSE event");
                }
                switch (item.kind()) {
                    case EVENT -> {
                        return item.event();
                    }
                    case COMMENT -> {
                        // heartbeat comment; keep waiting for next data event
                    }
                    case EOF -> throw new AssertionError("Unexpected EOF while waiting for SSE event");
                    case ERROR -> throw new AssertionError("SSE stream error while waiting for event", item.error());
                }
            }
        }

        SseEvent nextEvent() {
            return nextEvent(DEFAULT_TIMEOUT);
        }

        /** Polls the next raw SSE item (event, comment, EOF, or error), returning {@code null} on timeout. */
        SseItem pollItem(Duration timeout) {
            return pollItem(timeout.toNanos());
        }

        private SseItem pollItem(long timeoutNanos) {
            try {
                return queue.poll(timeoutNanos, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for SSE item", e);
            }
        }

        /**
         * Waits for the stream to close cleanly (EOF), ignoring heartbeat comments.
         * Fails if an unexpected SSE event arrives or the timeout elapses before EOF.
         */
        void awaitEof(Duration timeout) {
            long deadlineNanos = System.nanoTime() + timeout.toNanos();
            while (true) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    throw new AssertionError("Timed out after " + timeout + " waiting for SSE stream EOF");
                }
                SseItem item = pollItem(remainingNanos);
                if (item == null) {
                    throw new AssertionError("Timed out after " + timeout + " waiting for SSE stream EOF");
                }
                switch (item.kind()) {
                    case EOF -> {
                        return;
                    }
                    case COMMENT -> {
                        // ignore heartbeats before EOF
                    }
                    case EVENT -> throw new AssertionError(
                            "Expected EOF, but received unexpected SSE event: " + item.event());
                    case ERROR -> throw new AssertionError("SSE stream error while awaiting EOF", item.error());
                }
            }
        }

        void awaitEof() {
            awaitEof(DEFAULT_TIMEOUT);
        }

        /**
         * Verifies that no SSE event (and no EOF/error) arrives for {@code quietWindow}; heartbeat comments are allowed.
         */
        void assertNoEventFor(Duration quietWindow) {
            long deadlineNanos = System.nanoTime() + quietWindow.toNanos();
            while (true) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    return;
                }
                SseItem item = pollItem(remainingNanos);
                if (item == null) {
                    return;
                }
                switch (item.kind()) {
                    case COMMENT -> {
                        // heartbeat allowed
                    }
                    case EVENT -> throw new AssertionError("Expected no SSE event, but received: " + item.event());
                    case EOF -> throw new AssertionError("Expected stream to stay open, but received EOF");
                    case ERROR -> throw new AssertionError("Unexpected SSE stream error", item.error());
                }
            }
        }

        /**
         * Collects all heartbeat comment lines arriving over {@code window}, failing on any unexpected event or EOF.
         */
        List<String> collectCommentsFor(Duration window) {
            List<String> comments = new ArrayList<>();
            long deadlineNanos = System.nanoTime() + window.toNanos();
            while (true) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    return comments;
                }
                SseItem item = pollItem(remainingNanos);
                if (item == null) {
                    return comments;
                }
                switch (item.kind()) {
                    case COMMENT -> comments.add(item.comment());
                    case EVENT -> throw new AssertionError(
                            "Expected only heartbeat comments, but received SSE event: " + item.event());
                    case EOF -> throw new AssertionError(
                            "Expected stream to stay open during heartbeat window, but received EOF");
                    case ERROR -> throw new AssertionError("Unexpected SSE stream error during heartbeat window", item.error());
                }
            }
        }

        private void offerEvent(SseEvent event) {
            if (VIEWERS_EVENT.equals(event.event())) {
                viewersQueue.offer(event);
            } else {
                queue.offer(SseItem.ofEvent(event));
            }
        }

        /** FEAT-026: waits for the next {@code viewers} event; fails on timeout. */
        SseEvent nextViewersEvent(Duration timeout) {
            SseEvent event = pollViewersEvent(timeout);
            if (event == null) {
                throw new AssertionError("Timed out after " + timeout + " waiting for a 'viewers' SSE event");
            }
            return event;
        }

        /** FEAT-026: the next {@code viewers} event, or {@code null} if none arrives within {@code timeout}. */
        SseEvent pollViewersEvent(Duration timeout) {
            try {
                return viewersQueue.poll(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for a 'viewers' SSE event", e);
            }
        }

        /** FEAT-026: removes and returns every {@code viewers} event received so far. */
        List<SseEvent> drainViewersEvents() {
            List<SseEvent> drained = new ArrayList<>();
            viewersQueue.drainTo(drained);
            return drained;
        }

        /** FEAT-026: verifies that no {@code viewers} event arrives within {@code window}. */
        void assertNoViewersEventFor(Duration window) {
            SseEvent event = pollViewersEvent(window);
            if (event != null) {
                throw new AssertionError("Expected no 'viewers' SSE event within " + window + ", but received: " + event);
            }
        }

        private void readLoop() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(bodyStream, StandardCharsets.UTF_8))) {
                String currentId = null;
                String currentEvent = null;
                StringBuilder currentData = null;
                boolean hasFields = false;

                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (hasFields) {
                            String dataStr = currentData == null ? "" : currentData.toString();
                            offerEvent(new SseEvent(currentId, currentEvent, dataStr));
                            currentId = null;
                            currentEvent = null;
                            currentData = null;
                            hasFields = false;
                        }
                        continue;
                    }
                    if (line.startsWith(":")) {
                        queue.offer(SseItem.ofComment(line));
                        continue;
                    }
                    int colon = line.indexOf(':');
                    String field = colon >= 0 ? line.substring(0, colon) : line;
                    String value = colon >= 0 ? line.substring(colon + 1) : "";
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    switch (field) {
                        case "id" -> {
                            currentId = value;
                            hasFields = true;
                        }
                        case "event" -> {
                            currentEvent = value;
                            hasFields = true;
                        }
                        case "data" -> {
                            if (currentData == null) {
                                currentData = new StringBuilder();
                            } else {
                                currentData.append('\n');
                            }
                            currentData.append(value);
                            hasFields = true;
                        }
                        default -> {
                            // ignore retry or unknown SSE fields
                        }
                    }
                }
                if (hasFields) {
                    String dataStr = currentData == null ? "" : currentData.toString();
                    offerEvent(new SseEvent(currentId, currentEvent, dataStr));
                }
                queue.offer(SseItem.ofEof());
            } catch (IOException e) {
                if (!closed.get()) {
                    queue.offer(SseItem.ofError(e));
                }
            } finally {
                if (!closed.get()) {
                    try {
                        bodyStream.close();
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                try {
                    bodyStream.close();
                } catch (IOException ignored) {
                    // best effort
                }
                if (readerThread != null) {
                    readerThread.interrupt();
                }
                client.shutdownNow();
            }
        }
    }

    /** Opens an SSE stream with full control over headers. */
    static SseConnection openStreamRaw(
            int port,
            String auctionId,
            String rawAuthorizationHeader,
            String acceptHeader,
            String requestId,
            String lastEventId)
            throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + liveStreamPath(auctionId)))
                .GET();
        if (acceptHeader != null) {
            req.header("Accept", acceptHeader);
        }
        if (rawAuthorizationHeader != null) {
            req.header("Authorization", rawAuthorizationHeader);
        }
        if (requestId != null) {
            req.header("X-Request-Id", requestId);
        }
        if (lastEventId != null) {
            req.header("Last-Event-ID", lastEventId);
        }
        HttpResponse<InputStream> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
        return new SseConnection(client, resp, true);
    }

    static SseConnection openStream(int port, String auctionId, String bearerToken)
            throws IOException, InterruptedException {
        String auth = bearerToken == null ? null : "Bearer " + bearerToken;
        return openStreamRaw(port, auctionId, auth, "text/event-stream", null, null);
    }

    static SseConnection openStream(int port, String auctionId) throws IOException, InterruptedException {
        return openStream(port, auctionId, null);
    }

    // ------------------------------------------------------------------ JSON & contract assertions

    static Map<String, Object> parseJson(String json) {
        return JSON.readValue(json, MAP_TYPE);
    }

    /** Asserts the connection opened with 200 and {@code text/event-stream} content type. */
    static void assertStreamOpened(SseConnection conn) {
        assertThat(conn.statusCode())
                .as("status of SSE open (body=%s)", conn.nonStreamBody())
                .isEqualTo(200);
        assertThat(conn.contentType()).startsWith("text/event-stream");
    }

    /** Asserts a non-200 error response on {@code GET /live} is RFC 7807 {@code application/problem+json}. */
    static Map<String, Object> assertSseProblem(
            SseConnection conn, int expectedStatus, String expectedErrorCode, String expectedRequestId) {
        assertThat(conn.statusCode())
                .as("status of %s", conn.nonStreamBody())
                .isEqualTo(expectedStatus);
        assertThat(conn.contentType()).startsWith("application/problem+json");
        assertThat(conn.nonStreamBody()).isNotBlank();
        Map<String, Object> body = parseJson(conn.nonStreamBody());
        assertThat(((Number) body.get("status")).intValue()).isEqualTo(expectedStatus);
        assertThat(body.get("errorCode")).isEqualTo(expectedErrorCode);
        assertThat((String) body.get("requestId")).isNotBlank();
        if (expectedRequestId != null) {
            assertThat(conn.header("X-Request-Id")).contains(expectedRequestId);
            assertThat(body.get("requestId")).isEqualTo(expectedRequestId);
        }
        return body;
    }

    static Map<String, Object> assertSseProblem(SseConnection conn, int expectedStatus, String expectedErrorCode) {
        return assertSseProblem(conn, expectedStatus, expectedErrorCode, null);
    }

    /** Verifies frame {@code id} equals {@code data.seq} and returns {@code seq}. */
    static long assertEventNameAndSeq(SseEvent ev, String expectedEventName, Map<String, Object> data) {
        assertThat(ev.event()).isEqualTo(expectedEventName);
        assertThat(data.get("seq")).isInstanceOf(Number.class);
        long seq = seqOf(data);
        assertThat(seq).isGreaterThanOrEqualTo(0L);
        assertThat(ev.id()).isEqualTo(String.valueOf(seq));
        return seq;
    }

    /** Asserts exact {@code snapshot} event shape and returns its parsed JSON map. */
    static Map<String, Object> assertSnapshotEvent(SseEvent ev, String expectedAuctionStatus) {
        Map<String, Object> data = ev.json();
        assertEventNameAndSeq(ev, "snapshot", data);
        assertThat(data).containsOnlyKeys(LIVE_STATE_KEYS);
        assertThat(data.get("auctionStatus")).isEqualTo(expectedAuctionStatus);
        return data;
    }

    /** Asserts exact {@code lot-opened} event shape and returns its parsed JSON map. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> assertLotOpenedEvent(SseEvent ev, long expectedSeq) {
        Map<String, Object> data = ev.json();
        long seq = assertEventNameAndSeq(ev, "lot-opened", data);
        assertThat(seq).isEqualTo(expectedSeq);
        assertThat(data).containsOnlyKeys(LOT_OPENED_KEYS);
        Map<String, Object> lot = (Map<String, Object>) data.get("lot");
        assertThat(lot).isNotNull().containsOnlyKeys(LOT_KEYS);
        assertValidUuid((String) lot.get("lotId"));
        assertThat((Map<String, Object>) lot.get("player")).isNotNull().containsOnlyKeys(LOT_PLAYER_KEYS);
        assertTeamKeys((List<Map<String, Object>>) data.get("teams"));
        assertThat((Map<String, Object>) data.get("counts")).containsOnlyKeys(COUNTS_KEYS);
        return data;
    }

    /** Asserts exact {@code bid} event shape and returns its parsed JSON map. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> assertBidEvent(SseEvent ev, long expectedSeq) {
        Map<String, Object> data = ev.json();
        long seq = assertEventNameAndSeq(ev, "bid", data);
        assertThat(seq).isEqualTo(expectedSeq);
        assertThat(data).containsOnlyKeys(BID_EVENT_KEYS);
        Map<String, Object> bid = (Map<String, Object>) data.get("bid");
        assertThat(bid).isNotNull().containsOnlyKeys(BID_ENTRY_KEYS);
        String at = (String) bid.get("at");
        assertThat(at).isNotBlank().endsWith("Z");
        Instant.parse(at);
        Map<String, Object> lot = (Map<String, Object>) data.get("lot");
        assertThat(lot).isNotNull().containsOnlyKeys(LOT_KEYS);
        assertTeamKeys((List<Map<String, Object>>) data.get("teams"));
        assertThat((Map<String, Object>) data.get("counts")).containsOnlyKeys(COUNTS_KEYS);
        return data;
    }

    /** Asserts exact {@code sold} event shape and returns its parsed JSON map. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> assertSoldEvent(SseEvent ev, long expectedSeq) {
        Map<String, Object> data = ev.json();
        long seq = assertEventNameAndSeq(ev, "sold", data);
        assertThat(seq).isEqualTo(expectedSeq);
        assertThat(data).containsOnlyKeys(SOLD_EVENT_KEYS);
        Map<String, Object> sale = (Map<String, Object>) data.get("sale");
        assertThat(sale).isNotNull().containsOnlyKeys(SALE_KEYS);
        String soldAt = (String) sale.get("soldAt");
        assertThat(soldAt).isNotBlank().endsWith("Z");
        Instant.parse(soldAt);
        Map<String, Object> purse = (Map<String, Object>) data.get("purse");
        assertThat(purse).isNotNull().containsOnlyKeys(PURSE_KEYS);
        List<Map<String, Object>> teams = (List<Map<String, Object>>) data.get("teams");
        assertTeamKeys(teams);
        for (Map<String, Object> team : teams) {
            assertThat(team.get("maxBid")).isNull();
            assertThat(team.get("canBid")).isNull();
        }
        assertThat((Map<String, Object>) data.get("counts")).containsOnlyKeys(COUNTS_KEYS);
        return data;
    }

    /** Asserts exact {@code unsold} event shape and returns its parsed JSON map. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> assertUnsoldEvent(
            SseEvent ev, long expectedSeq, long expectedPlayerId, int available, int inBidding, int sold, int unsold) {
        Map<String, Object> data = ev.json();
        long seq = assertEventNameAndSeq(ev, "unsold", data);
        assertThat(seq).isEqualTo(expectedSeq);
        assertThat(data).containsOnlyKeys(UNSOLD_EVENT_KEYS);
        assertThat(((Number) data.get("playerId")).longValue()).isEqualTo(expectedPlayerId);
        List<Map<String, Object>> teams = (List<Map<String, Object>>) data.get("teams");
        assertTeamKeys(teams);
        for (Map<String, Object> team : teams) {
            assertThat(team.get("maxBid")).isNull();
            assertThat(team.get("canBid")).isNull();
        }
        assertCounts(data, available, inBidding, sold, unsold);
        return data;
    }

    /** Asserts exact {@code auction-completed} event shape and returns its parsed JSON map. */
    static Map<String, Object> assertAuctionCompletedEvent(
            SseEvent ev, long expectedSeq, String expectedCompletedAt, int available, int inBidding, int sold, int unsold) {
        Map<String, Object> data = ev.json();
        long seq = assertEventNameAndSeq(ev, "auction-completed", data);
        assertThat(seq).isEqualTo(expectedSeq);
        assertThat(data).containsOnlyKeys(AUCTION_COMPLETED_KEYS);
        assertThat(data.get("auctionStatus")).isEqualTo("COMPLETED");
        String completedAt = (String) data.get("completedAt");
        assertThat(completedAt).isNotBlank().endsWith("Z");
        Instant.parse(completedAt);
        if (expectedCompletedAt != null) {
            assertThat(Instant.parse(completedAt)).isEqualTo(Instant.parse(expectedCompletedAt));
        }
        assertCounts(data, available, inBidding, sold, unsold);
        return data;
    }

    /**
     * FEAT-026 API Contract: SSE event {@code viewers} with data exactly {@code { "count": n }}, n an integer
     * &gt;= 0 (BR-4). Returns the count.
     */
    static int assertViewersEvent(SseEvent ev) {
        assertThat(ev.event()).isEqualTo(VIEWERS_EVENT);
        Map<String, Object> data = ev.json();
        assertThat(data).as("viewers event data %s", ev.data()).containsOnlyKeys("count");
        assertThat(data.get("count")).as("viewers count must be an integer").isInstanceOfAny(Integer.class, Long.class);
        int count = ((Number) data.get("count")).intValue();
        assertThat(count).as("viewers count (BR-4: never negative)").isGreaterThanOrEqualTo(0);
        return count;
    }

    static void assertViewersEvent(SseEvent ev, int expectedCount) {
        assertThat(assertViewersEvent(ev)).as("viewers event count (data %s)", ev.data()).isEqualTo(expectedCount);
    }

    static void assertTeamKeys(List<Map<String, Object>> teams) {
        assertThat(teams).isNotNull();
        for (Map<String, Object> team : teams) {
            assertThat(team).containsOnlyKeys(TEAM_KEYS);
        }
    }

    static void assertNoFullPhonesInRaw(String raw, LiveFixture fixture, TestUser... extraUsers) {
        assertThat(raw).doesNotContain(fixture.a().phone());
        for (TestUser owner : fixture.setup().owners()) {
            assertThat(raw).doesNotContain(owner.phone());
        }
        for (TestUser u : extraUsers) {
            assertThat(raw).doesNotContain(u.phone());
        }
    }
}
