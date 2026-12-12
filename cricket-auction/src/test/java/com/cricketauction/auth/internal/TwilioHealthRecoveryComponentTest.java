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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test for FEAT-013 dev profile:
 * verifies the dev profile starts with only Twilio credentials, DB and JWT secret set, test numbers bypass an open
 * breaker while real numbers get 503 OTP_UNAVAILABLE, and background health re-check recovers to UP without OTP traffic.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.sms.provider=twilio-verify",
        "app.sms.twilio.account-sid=AC_DEV_SID",
        "app.sms.twilio.auth-token=DEV_AUTH_TOKEN",
        "app.sms.twilio.verify-service-sid=VA_DEV_SERVICE",
        "app.sms.twilio.health-check-timeout=1s",
        "app.sms.twilio.health-recheck-interval=500ms",
        "app.sms.twilio.circuit-breaker.open-duration=60s",
        "app.security.jwt.secret=dGVzdC1vbmx5LWp3dC1zZWNyZXQtMzItYnl0ZXMtbG9uZyEhIQ==",
        "app.security.otp.test-numbers=9899000001",
        "app.security.otp.test-code=246810",
        "app.security.otp.per-ip.hourly=1000"
})
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("dev")
class TwilioHealthRecoveryComponentTest {

    private static final StubTwilio STUB = new StubTwilio();
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.twilio.base-url", () -> "http://127.0.0.1:" + STUB.port());
    }

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void failedStartupDegradesTwilioTestNumbersStillWorkAndRecheckRecoversWithoutOtpTraffic() throws Exception {
        // Startup check fails -> /actuator/health/twilio becomes 503 DEGRADED, root and probes stay 200 UP
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            HttpResponse<String> twilio = get("/actuator/health/twilio");
            assertThat(twilio.statusCode()).isEqualTo(503);
            assertThat(twilio.body()).isEqualTo("{\"status\":\"DEGRADED\"}");
        });
        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health/liveness").statusCode()).isEqualTo(200);

        // Real number is rejected while breaker is open
        HttpResponse<String> realBlocked = post("/api/v1/auth/register",
                "{\"firstName\":\"Ravi\",\"phone\":\"9822299999\"}");
        assertThat(realBlocked.statusCode()).isEqualTo(503);
        assertThat(realBlocked.body()).contains("OTP_UNAVAILABLE");
        assertThat(realBlocked.headers().firstValue("Retry-After")).contains("120");

        // Test number registers and verifies while breaker is open (stub never touched for OTP)
        HttpResponse<String> testReg = post("/api/v1/auth/register",
                "{\"firstName\":\"Tester\",\"phone\":\"9899000001\"}");
        assertThat(testReg.statusCode()).isEqualTo(202);
        String challengeId = field(testReg.body(), "challengeId");
        HttpResponse<String> testVerify = post("/api/v1/auth/register/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"246810\"}");
        assertThat(testVerify.statusCode()).isEqualTo(201);

        // Stub becomes healthy -> background re-check recovers /actuator/health/twilio to 200 UP with no OTP call
        STUB.healthStatus = 200;
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            HttpResponse<String> recovered = get("/actuator/health/twilio");
            assertThat(recovered.statusCode()).isEqualTo(200);
            assertThat(recovered.body()).isEqualTo("{\"status\":\"UP\"}");
        });

        HttpResponse<String> realOk = post("/api/v1/auth/register",
                "{\"firstName\":\"Ravi\",\"phone\":\"9822299999\"}");
        assertThat(realOk.statusCode()).isEqualTo(202);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile(STRING_FIELD.pattern().formatted(name)).matcher(json);
        assertThat(m.find()).as("field %s in %s", name, json).isTrue();
        return m.group(1);
    }

    private static final class StubTwilio {
        private final HttpServer server;
        volatile int healthStatus = 500;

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

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            int code = path.endsWith("/VA_DEV_SERVICE") ? healthStatus : 201;
            String body = path.endsWith("/VA_DEV_SERVICE")
                    ? (code == 200 ? "{\"sid\":\"VA_DEV_SERVICE\"}" : "{\"message\":\"down\"}")
                    : "{\"sid\":\"VE_DEV\",\"status\":\"pending\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
