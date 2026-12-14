package com.cricketauction.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.StoredBlob;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class S3BlobStorageTest {

    private HttpServer server;
    private final Set<String> buckets = ConcurrentHashMap.newKeySet();
    private final Map<String, StoredBlob> objects = new ConcurrentHashMap<>();
    private final AtomicInteger headBucketCalls = new AtomicInteger();
    private volatile boolean failPuts;
    private S3BlobStorage storage;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        BlobProperties props = new BlobProperties(
                "s3",
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "cricket-auction",
                "us-east-1",
                "test-key",
                "test-secret");
        storage = new S3BlobStorage(props);
    }

    @AfterEach
    void stopServer() {
        storage.destroy();
        server.stop(0);
    }

    @Test
    void createsMissingBucketThenPutsGetsAndDeletesObject() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};
        storage.put("players/1/10/a.jpg", "image/jpeg", jpeg);

        assertThat(buckets).contains("cricket-auction");
        assertThat(headBucketCalls.get()).isEqualTo(1);

        StoredBlob loaded = storage.get("players/1/10/a.jpg").orElseThrow();
        assertThat(loaded.contentType()).isEqualTo("image/jpeg");
        assertThat(loaded.bytes()).isEqualTo(jpeg);

        // Second put skips bucket check
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        storage.put("players/1/10/b.png", "image/png", png);
        assertThat(headBucketCalls.get()).isEqualTo(1);

        storage.delete("players/1/10/a.jpg");
        assertThat(storage.get("players/1/10/a.jpg")).isEmpty();
        storage.delete("players/1/10/missing.jpg");
    }

    @Test
    void putFailureMapsTo503BlobStorageUnavailable() {
        buckets.add("cricket-auction");
        failPuts = true;

        assertThatThrownBy(() -> storage.put("players/1/10/fail.jpg", "image/jpeg", new byte[]{1, 2, 3}))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.errorCode()).isEqualTo("BLOB_STORAGE_UNAVAILABLE");
                });
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        int slash = trimmed.indexOf('/');

        if (slash < 0 || slash == trimmed.length() - 1) {
            String bucket = slash < 0 ? trimmed : trimmed.substring(0, slash);
            if ("HEAD".equals(method)) {
                headBucketCalls.incrementAndGet();
                respond(ex, buckets.contains(bucket) ? 200 : 404, null, new byte[0]);
                return;
            }
            if ("PUT".equals(method)) {
                ex.getRequestBody().readAllBytes();
                buckets.add(bucket);
                respond(ex, 200, null, new byte[0]);
                return;
            }
        }

        String key = trimmed.substring(slash + 1);
        switch (method) {
            case "PUT" -> {
                byte[] body = ex.getRequestBody().readAllBytes();
                if (failPuts) {
                    respond(ex, 500, "application/xml",
                            "<Error><Code>InternalError</Code><Message>down</Message></Error>"
                                    .getBytes(StandardCharsets.UTF_8));
                    return;
                }
                String ct = ex.getRequestHeaders().getFirst("Content-Type");
                objects.put(key, new StoredBlob(ct, body));
                respond(ex, 200, null, new byte[0]);
            }
            case "GET" -> {
                StoredBlob blob = objects.get(key);
                if (blob == null) {
                    respond(ex, 404, "application/xml",
                            "<Error><Code>NoSuchKey</Code><Message>missing</Message></Error>"
                                    .getBytes(StandardCharsets.UTF_8));
                    return;
                }
                respond(ex, 200, blob.contentType(), blob.bytes());
            }
            case "DELETE" -> {
                objects.remove(key);
                respond(ex, 204, null, new byte[0]);
            }
            default -> respond(ex, 405, null, new byte[0]);
        }
    }

    private static void respond(HttpExchange ex, int status, String contentType, byte[] body) throws IOException {
        if (contentType != null) {
            ex.getResponseHeaders().add("Content-Type", contentType);
        }
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
        ex.close();
    }
}
