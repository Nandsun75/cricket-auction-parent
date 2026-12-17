package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cricketauction.TestcontainersConfiguration;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test for FEAT-013 with {@code app.sms.provider=twilio-verify} against a JDK HttpServer stub:
 * verifies Twilio Verify calls, startup health check, actuator health group, Prometheus metric, breaker opening
 * and FinalLog events without touching the real Twilio API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.sms.provider=twilio-verify",
        "app.sms.twilio.account-sid=AC_TEST_SID",
        "app.sms.twilio.auth-token=TEST_AUTH_TOKEN",
        "app.sms.twilio.verify-service-sid=VA_TEST_SERVICE",
        "app.sms.twilio.call-timeout=1s",
        "app.sms.twilio.health-check-timeout=2s",
        "app.sms.twilio.health-recheck-interval=120s",
        "app.sms.twilio.circuit-breaker.open-duration=1s",
        "app.security.jwt.secret=dGVzdC1vbmx5LWp3dC1zZWNyZXQtMzItYnl0ZXMtbG9uZyEhIQ==",
        "app.security.otp.per-ip.hourly=1000"
})
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TwilioVerifyComponentTest {

    private static final StubTwilio STUB = new StubTwilio();
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.twilio.base-url", () -> "http://127.0.0.1:" + STUB.port());
    }

    @LocalServerPort
    int port;

    @Autowired
    HealthIndicator twilioVerifyHealthIndicator;

    private final HttpClient http = HttpClient.newHttpClient();
    private int phoneSeq = 0;
    private int reqSeq = 0;

    @BeforeEach
    void resetStub() {
        STUB.resetToHealthy();
    }

    @Test
    @Order(1)
    void healthyStartupChecksTwilioAndExposesHealthDetailsAndPrometheusMetric(CapturedOutput output) throws Exception {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(STUB.healthGets.get()).isGreaterThanOrEqualTo(1);
            Health health = twilioVerifyHealthIndicator.health();
            assertThat(health.getStatus().getCode()).isEqualTo("UP");
            assertThat(health.getDetails()).containsEntry("breakerState", "CLOSED").containsKey("lastCheckedAt");
        });

        HttpResponse<String> twilioHealth = get("/actuator/health/twilio");
        assertThat(twilioHealth.statusCode()).isEqualTo(200);
        assertThat(twilioHealth.body()).isEqualTo("{\"status\":\"UP\"}");

        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);

        HttpResponse<String> metrics = get("/actuator/prometheus");
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body()).contains("resilience4j_circuitbreaker_state{");
        assertThat(metrics.body()).contains("name=\"twilio-verify\"");

        assertThat(output.getOut()).contains("twilio.health-check").doesNotContain("TEST_AUTH_TOKEN");
    }

    @Test
    @Order(2)
    void registerVerifyAndFailureFinalLogEventsAndCircuitBreakerWorkEndToEnd(CapturedOutput output) throws Exception {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(get("/actuator/health/twilio").statusCode()).isEqualTo(200));

        // 1. Successful start + failing check + successful check -> 3 calls in window (1 failure, 2 successes)
        String phone = nextPhone();
        String regId = nextReq();
        HttpResponse<String> reg = post("/api/v1/auth/register", regId,
                "{\"firstName\":\"Ravi\",\"phone\":\"" + phone + "\"}");
        assertThat(reg.statusCode()).isEqualTo(202);
        String challengeId = field(reg.body(), "challengeId");

        // Failing check logs otp.check-failed
        STUB.checkStatus = 500;
        String checkFailReq = nextReq();
        HttpResponse<String> failedCheck = post("/api/v1/auth/register/verify", checkFailReq,
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"123456\"}");
        assertThat(failedCheck.statusCode()).isEqualTo(503);
        assertThat(failedCheck.body()).contains("OTP_CHECK_FAILED");
        assertThat(failedCheck.headers().firstValue("Retry-After")).contains("120");

        // Recover check -> 201
        STUB.checkStatus = 200;
        HttpResponse<String> okVerify = post("/api/v1/auth/register/verify", nextReq(),
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"123456\"}");
        assertThat(okVerify.statusCode()).isEqualTo(201);

        // 2. Two failing starts bring the window to 5 calls with 3 failures (60% >= 50%), opening the breaker
        STUB.startStatus = 500;
        for (int i = 0; i < 2; i++) {
            HttpResponse<String> failStart = post("/api/v1/auth/register", "req-fail-" + i,
                    "{\"firstName\":\"Ravi\",\"phone\":\"" + nextPhone() + "\"}");
            assertThat(failStart.statusCode()).isEqualTo(503);
            assertThat(failStart.body()).contains("OTP_SEND_FAILED");
        }

        // Breaker is now OPEN -> /actuator/health/twilio is 503 DEGRADED, /actuator/health stays 200 UP
        HttpResponse<String> degraded = get("/actuator/health/twilio");
        assertThat(degraded.statusCode()).isEqualTo(503);
        assertThat(degraded.body()).isEqualTo("{\"status\":\"DEGRADED\"}");
        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);

        String openReq = nextReq();
        HttpResponse<String> openAnswer = post("/api/v1/auth/register", openReq,
                "{\"firstName\":\"Ravi\",\"phone\":\"" + nextPhone() + "\"}");
        assertThat(openAnswer.statusCode()).isEqualTo(503);
        assertThat(openAnswer.body()).contains("OTP_UNAVAILABLE")
                .contains("Our servers are busy right now. Please try again in 2 minutes.");
        assertThat(openAnswer.headers().firstValue("Retry-After")).contains("120");

        // Wait open-duration (1s) and close with 3 trial calls
        Thread.sleep(1200);
        STUB.startStatus = 201;
        for (int i = 0; i < 3; i++) {
            assertThat(post("/api/v1/auth/register", nextReq(),
                    "{\"firstName\":\"Ravi\",\"phone\":\"" + nextPhone() + "\"}").statusCode()).isEqualTo(202);
        }
        assertThat(get("/actuator/health/twilio").statusCode()).isEqualTo(200);

        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains(checkFailReq) && l.contains("otp.check-failed"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-fail-0") && l.contains("otp.send-failed"));
        assertThat(finalLogs).anyMatch(l -> l.contains(openReq) && l.contains("otp.circuit-open"));
        assertThat(output.getOut()).doesNotContain("TEST_AUTH_TOKEN").doesNotContain(phone);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String requestId, String json) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", requestId)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String nextPhone() {
        return "9822200%03d".formatted(phoneSeq++);
    }

    private String nextReq() {
        return "req-f13-" + (reqSeq++);
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile(STRING_FIELD.pattern().formatted(name)).matcher(json);
        assertThat(m.find()).as("field %s in %s", name, json).isTrue();
        return m.group(1);
    }

    private static final class StubTwilio {
        private final HttpServer server;
        final AtomicInteger healthGets = new AtomicInteger();
        volatile int healthStatus = 200;
        volatile int startStatus = 201;
        volatile int checkStatus = 200;

        StubTwilio() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", this::handle);
                server.start();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        int port() {
            return server.getAddress().getPort();
        }

        void resetToHealthy() {
            healthStatus = 200;
            startStatus = 201;
            checkStatus = 200;
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            int code;
            String body;
            if ("GET".equals(exchange.getRequestMethod()) && path.endsWith("/VA_TEST_SERVICE")) {
                healthGets.incrementAndGet();
                code = healthStatus;
                body = code == 200 ? "{\"sid\":\"VA_TEST_SERVICE\"}" : "{\"message\":\"error\"}";
            } else if (path.endsWith("/Verifications")) {
                code = startStatus;
                body = code < 300 ? "{\"sid\":\"VE_TEST\",\"status\":\"pending\"}" : "{\"message\":\"error\"}";
            } else if (path.endsWith("/VerificationCheck")) {
                code = checkStatus;
                body = code < 300 ? "{\"sid\":\"VE_TEST\",\"status\":\"approved\"}" : "{\"message\":\"error\"}";
            } else {
                code = 404;
                body = "{}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
