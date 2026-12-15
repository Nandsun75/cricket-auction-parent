package com.cricketauction.bidding.internal;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight SSE test client for component tests (FEAT-018).
 */
final class SseTestClient implements Closeable {

    record Frame(String id, String event, String data, String comment, boolean eof) {
        static Frame endOfStream() {
            return new Frame(null, null, null, null, true);
        }
    }

    private final int statusCode;
    private final String contentType;
    private final InputStream stream;
    private final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
    private final CountDownLatch eofLatch = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread readerThread;

    private SseTestClient(int statusCode, String contentType, InputStream stream) {
        this.statusCode = statusCode;
        this.contentType = contentType;
        this.stream = stream;
        this.readerThread = Thread.ofVirtual().start(this::readLoop);
    }

    static SseTestClient connect(HttpClient http, int port, String path, String requestId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "text/event-stream")
                .header("X-Request-Id", requestId)
                .GET();
        HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        return new SseTestClient(response.statusCode(), contentType, response.body());
    }

    int statusCode() {
        return statusCode;
    }

    String contentType() {
        return contentType;
    }

    Frame nextEvent(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("Timed out waiting for SSE event");
            }
            Frame frame = frames.poll(remaining, TimeUnit.NANOSECONDS);
            if (frame == null) {
                throw new AssertionError("Timed out waiting for SSE event");
            }
            if (frame.eof()) {
                throw new AssertionError("SSE stream ended unexpectedly before event arrived");
            }
            if (frame.event() != null) {
                return frame;
            }
        }
    }

    boolean awaitEof(long timeout, TimeUnit unit) throws InterruptedException {
        return eofLatch.await(timeout, unit);
    }

    private void readLoop() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String id = null;
            String event = null;
            StringBuilder data = new StringBuilder();
            String line;
            while (!closed.get() && (line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (event != null || !data.isEmpty() || id != null) {
                        frames.offer(new Frame(id, event, data.toString(), null, false));
                        id = null;
                        event = null;
                        data.setLength(0);
                    }
                } else if (line.startsWith(":")) {
                    frames.offer(new Frame(null, null, null, line.substring(1).trim(), false));
                } else if (line.startsWith("id:")) {
                    id = line.substring(3).trim();
                } else if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(line.substring(5).trim());
                }
            }
        } catch (Exception ignored) {
            // Stream closed from client or server side.
        } finally {
            frames.offer(Frame.endOfStream());
            eofLatch.countDown();
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            try {
                stream.close();
            } catch (Exception ignored) {
            }
            readerThread.interrupt();
        }
    }
}
