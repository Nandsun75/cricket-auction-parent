package com.cricketauction.functional;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Stand-in for the Twilio Verify v2 REST API (FEAT-013 preface: JDK HttpServer, never the real Twilio, dummy credentials).
 * One stub per test class; the handlers are replaced per test, the received requests are kept (tests filter by
 * the phone number in {@code To}, so earlier tests of the class cannot disturb later ones).
 */
final class TwilioStub {

    static final String ACCOUNT_SID = "ACfunctionaltest00000000000000000000";
    static final String AUTH_TOKEN = "functional-test-token";
    static final String SERVICE_SID = "VAfunctionaltest00000000000000000000";
    static final String EXPECTED_AUTH =
            "Basic " + Base64.getEncoder().encodeToString((ACCOUNT_SID + ":" + AUTH_TOKEN).getBytes(StandardCharsets.UTF_8));

    // Configuration keys named in the story (base-url, health-recheck-interval). The two shortened-timing keys
    // below are NOT named in the story: assumed names, see the Test Coverage note (pending BA/developer answer).
    static final String KEY_BASE_URL = "app.sms.twilio.base-url";
    static final String KEY_RECHECK = "app.sms.twilio.health-recheck-interval";
    static final String KEY_HEALTH_LIMIT = "app.sms.twilio.health-check-timeout";
    static final String KEY_OPEN_DURATION = "app.sms.twilio.circuit-breaker.open-duration";

    record Req(String method, String path, String auth, Map<String, String> form) {
        String to() {
            return form.get("To");
        }
    }

    record Reply(int status, String body, long delayMillis) {
        static Reply json(int status, String body) {
            return new Reply(status, body, 0);
        }

        Reply after(long millis) {
            return new Reply(status, body, millis);
        }
    }

    static final Reply STARTED = Reply.json(201, "{\"sid\":\"VEstub00000000000000000000000001\",\"status\":\"pending\",\"channel\":\"sms\"}");
    static final Reply APPROVED = Reply.json(200, "{\"sid\":\"VEstub00000000000000000000000001\",\"status\":\"approved\",\"valid\":true}");
    static final Reply PENDING = Reply.json(200, "{\"sid\":\"VEstub00000000000000000000000001\",\"status\":\"pending\",\"valid\":false}");
    static final Reply NOT_FOUND = Reply.json(404, "{\"code\":20404,\"message\":\"The requested resource was not found\",\"status\":404}");
    static final Reply SERVER_ERROR = Reply.json(500, "{\"code\":20500,\"message\":\"Internal server error\",\"status\":500}");
    /** Verify's max-attempts lock on a start (error 60203). */
    static final Reply MAX_SEND_ATTEMPTS =
            Reply.json(429, "{\"code\":60203,\"message\":\"Max send attempts reached\",\"status\":429}");
    /** Verify's max-attempts lock on a check (error 60202). */
    static final Reply MAX_CHECK_ATTEMPTS =
            Reply.json(429, "{\"code\":60202,\"message\":\"Max check attempts reached\",\"status\":429}");
    static final Reply SERVICE_OK = Reply.json(200, "{\"sid\":\"" + SERVICE_SID + "\",\"friendly_name\":\"CricketAuction\"}");

    private final HttpServer server;
    private final List<Req> requests = new CopyOnWriteArrayList<>();
    volatile Function<Req, Reply> start = r -> STARTED;
    volatile Function<Req, Reply> check = r -> APPROVED;
    volatile Function<Req, Reply> health = r -> SERVICE_OK;

    private TwilioStub(HttpServer server) {
        this.server = server;
    }

    static TwilioStub start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            TwilioStub stub = new TwilioStub(server);
            server.createContext("/", stub::handle);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "twilio-stub");
                t.setDaemon(true);
                return t;
            }));
            server.start();
            return stub;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    String baseUrl() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Dummy credentials, the stub's base URL and the Twilio provider. */
    void register(DynamicPropertyRegistry registry) {
        registry.add(KEY_BASE_URL, this::baseUrl);
        registry.add("app.sms.twilio.account-sid", () -> ACCOUNT_SID);
        registry.add("app.sms.twilio.auth-token", () -> AUTH_TOKEN);
        registry.add("app.sms.twilio.verify-service-sid", () -> SERVICE_SID);
    }

    void defaults() {
        start = r -> STARTED;
        check = r -> APPROVED;
        health = r -> SERVICE_OK;
    }

    // ---------------------------------------------------------------- what the stub received

    List<Req> starts() {
        return requests.stream().filter(r -> "POST".equals(r.method()) && r.path().endsWith("/Verifications")).toList();
    }

    List<Req> checks() {
        return requests.stream().filter(r -> "POST".equals(r.method()) && r.path().endsWith("/VerificationCheck")).toList();
    }

    List<Req> healthGets() {
        return requests.stream().filter(r -> "GET".equals(r.method())).toList();
    }

    List<Req> startsTo(String phone) {
        return starts().stream().filter(r -> ("+91" + phone).equals(r.to())).toList();
    }

    List<Req> checksTo(String phone) {
        return checks().stream().filter(r -> ("+91" + phone).equals(r.to())).toList();
    }

    /** Number of start + check calls so far (health GETs excluded). */
    int otpCalls() {
        return starts().size() + checks().size();
    }

    int everything() {
        return requests.size();
    }

    /** Polls GET /actuator/health/twilio until it answers the given status; returns false on timeout. */
    static boolean awaitTwilioHealth(int expectedStatus, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (io.restassured.RestAssured.given().get("/actuator/health/twilio").statusCode() == expectedStatus) {
                return true;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- server

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        Map<String, String> form = new LinkedHashMap<>();
        String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!raw.isBlank()) {
            for (String pair : raw.split("&")) {
                int eq = pair.indexOf('=');
                String k = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                form.put(k, v);
            }
        }
        Req req = new Req(method, path, ex.getRequestHeaders().getFirst("Authorization"), form);
        requests.add(req);
        Reply reply;
        if ("POST".equals(method) && path.endsWith("/Verifications")) {
            reply = start.apply(req);
        } else if ("POST".equals(method) && path.endsWith("/VerificationCheck")) {
            reply = check.apply(req);
        } else if ("GET".equals(method) && path.matches("/v2/Services/[^/]+")) {
            reply = health.apply(req);
        } else {
            reply = Reply.json(404, "{\"code\":20404,\"message\":\"unknown\",\"status\":404}");
        }
        try {
            if (reply.delayMillis() > 0) {
                Thread.sleep(reply.delayMillis());
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(reply.status(), bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException | InterruptedException e) {
            // the client gave up (timeout): nothing to do
        } finally {
            ex.close();
        }
    }
}
