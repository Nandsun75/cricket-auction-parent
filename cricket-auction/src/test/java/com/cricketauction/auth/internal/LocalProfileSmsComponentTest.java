package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test for AC-22 (BR-14): {@code local} profile defaults to {@code fake}, and switches to
 * {@code twilio-verify} when {@code APP_SMS_PROVIDER=twilio-verify} is set.
 */
class LocalProfileSmsComponentTest {

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "app.security.otp.per-ip.hourly=1000"
    })
    @Import(TestcontainersConfiguration.class)
    @ActiveProfiles("local")
    class LocalDefaultsToFake {

        @LocalServerPort
        int port;

        @Autowired
        HealthIndicator twilioVerifyHealthIndicator;

        @Test
        void localWithoutOverrideUsesFakeAndReportsModeFake() throws Exception {
            Health health = twilioVerifyHealthIndicator.health();
            assertThat(health.getStatus().getCode()).isEqualTo("UP");
            assertThat(health.getDetails()).containsEntry("mode", "fake");

            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/register"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"firstName\":\"Ravi\",\"phone\":\"9833300001\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(202);
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "APP_SMS_PROVIDER=twilio-verify",
            "app.sms.twilio.account-sid=AC_LOCAL_SID",
            "app.sms.twilio.auth-token=LOCAL_AUTH_TOKEN",
            "app.sms.twilio.verify-service-sid=VA_LOCAL_SERVICE",
            "app.security.otp.per-ip.hourly=1000"
    })
    @Import(TestcontainersConfiguration.class)
    @ActiveProfiles("local")
    class LocalWithAppSmsProviderOverrideUsesTwilio {

        private static final StubTwilio STUB = new StubTwilio();

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry registry) {
            registry.add("app.sms.twilio.base-url", () -> "http://127.0.0.1:" + STUB.port());
        }

        @LocalServerPort
        int port;

        @Test
        void localWithTwilioOverrideCallsStubVerifications() throws Exception {
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/register"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"firstName\":\"Ravi\",\"phone\":\"9833300002\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(202);
            assertThat(STUB.verificationsCalls.get()).isEqualTo(1);
        }

        private static final class StubTwilio {
            private final HttpServer server;
            final AtomicInteger verificationsCalls = new AtomicInteger();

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
                int code = 200;
                String body = "{\"sid\":\"VA_LOCAL_SERVICE\"}";
                if (path.endsWith("/Verifications")) {
                    verificationsCalls.incrementAndGet();
                    code = 201;
                    body = "{\"sid\":\"VE_LOCAL\",\"status\":\"pending\"}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(code, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            }
        }
    }
}
