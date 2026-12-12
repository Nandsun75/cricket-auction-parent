package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
 * Developer component test of FEAT-012 with the token lifetimes shortened by test configuration
 * (AC-4, AC-7, AC-13): 1 s reuse grace, 5 s refresh inactivity, and a 2 s access-token TTL with the JWT
 * clock skew set to 0 (lead decision 2026-12-12: the skew is configurable via
 * {@code app.security.jwt.clock-skew}, 60 s by default).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.security.refresh.reuse-grace=1s", "app.security.refresh.inactivity-lifetime=5s",
                "app.security.jwt.ttl=2s", "app.security.jwt.clock-skew=0s"})
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class AuthRefreshExpiryComponentTest {

    private static final Path OUTBOX = createOutbox();
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.fake.outbox-file", () -> OUTBOX.toString());
        registry.add("app.security.otp.resend-wait", () -> "0s");
        registry.add("app.security.otp.per-ip.hourly", () -> "100");
        registry.add("app.security.otp.per-number.hourly", () -> "100");
        registry.add("app.security.otp.per-number.daily", () -> "100");
    }

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private static int phones = 0;
    private static int requests = 0;

    private record Session(String accessToken, String refreshToken) {
    }

    @Test
    void reuseAfterTheGracePeriodEndsOnlyThatSession() throws Exception {
        String phone = nextPhone();
        String r1 = newSession(phone).refreshToken();
        String s1 = loginSession(phone).refreshToken();
        String r2 = field(postRefresh(r1).body(), "refreshToken"); // R1 -> R2

        Thread.sleep(2000); // longer than the 1 s grace

        HttpResponse<String> reuse = postRefresh(r1);
        assertThat(reuse.statusCode()).isEqualTo(401);
        assertThat(reuse.body()).contains("INVALID_REFRESH_TOKEN");

        // the session is ended: its current token dies too; the user's other session survives
        assertThat(postRefresh(r2).statusCode()).isEqualTo(401);
        assertThat(postRefresh(s1).statusCode()).isEqualTo(200);
    }

    @Test
    void theInactivityLifetimeIsSliding() throws Exception {
        String r1 = newSession(nextPhone()).refreshToken();

        Thread.sleep(3000); // within the 5 s lifetime of the verify
        HttpResponse<String> second = postRefresh(r1);
        assertThat(second.statusCode()).isEqualTo(200);
        String r2 = field(second.body(), "refreshToken");

        Thread.sleep(4000); // more than 5 s after the original verify, within 5 s of the last refresh
        HttpResponse<String> third = postRefresh(r2);
        assertThat(third.statusCode()).as("the refreshed token got a fresh lifetime").isEqualTo(200);
        String r3 = field(third.body(), "refreshToken");

        Thread.sleep(7000); // unused for longer than the lifetime
        HttpResponse<String> expired = postRefresh(r3);
        assertThat(expired.statusCode()).isEqualTo(401);
        assertThat(expired.body()).contains("INVALID_REFRESH_TOKEN");
    }

    @Test
    void anExpiredAccessTokenIsUnauthenticatedWithZeroClockSkew() throws Exception {
        Session session = newSession(nextPhone());

        Thread.sleep(3000); // the 2 s TTL has passed; with a 0 s clock skew the token is now expired

        HttpResponse<String> logout = post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + session.refreshToken() + "\"}", session.accessToken());
        assertThat(logout.statusCode()).isEqualTo(401);
        assertThat(logout.body()).contains("\"errorCode\":\"UNAUTHENTICATED\"").contains("requestId");

        // the logout never happened: the session still refreshes
        assertThat(postRefresh(session.refreshToken()).statusCode()).isEqualTo(200);
    }

    // ------------------------------------------------------------- helpers

    private HttpResponse<String> postRefresh(String refreshToken) throws Exception {
        return post("/api/v1/auth/refresh", nextRequest(), "{\"refreshToken\":\"" + refreshToken + "\"}");
    }

    private String nextPhone() {
        return "9811102%03d".formatted(phones++);
    }

    private String nextRequest() {
        return "req-f12x-" + (requests++);
    }

    private HttpResponse<String> post(String path, String requestId, String json) throws Exception {
        return post(path, requestId, json, null);
    }

    private HttpResponse<String> post(String path, String requestId, String json, String bearer) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", requestId)
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private Session newSession(String phone) throws Exception {
        String challengeId = field(post("/api/v1/auth/register", nextRequest(),
                "{\"firstName\":\"Ravi\",\"phone\":\"" + phone + "\"}").body(), "challengeId");
        String code = lastOutboxCode(phone);
        HttpResponse<String> verify = post("/api/v1/auth/register/verify", nextRequest(),
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(verify.statusCode()).isEqualTo(201);
        return new Session(field(verify.body(), "accessToken"), field(verify.body(), "refreshToken"));
    }

    private Session loginSession(String phone) throws Exception {
        String challengeId = field(post("/api/v1/auth/login", nextRequest(),
                "{\"phone\":\"" + phone + "\"}").body(), "challengeId");
        String code = lastOutboxCode(phone);
        HttpResponse<String> verify = post("/api/v1/auth/login/verify", nextRequest(),
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(verify.statusCode()).isEqualTo(200);
        return new Session(field(verify.body(), "accessToken"), field(verify.body(), "refreshToken"));
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile(STRING_FIELD.pattern().formatted(name)).matcher(json);
        assertThat(m.find()).as("field %s in %s", name, json).isTrue();
        return m.group(1);
    }

    private static String lastOutboxCode(String phone) throws IOException {
        List<String> lines = Files.readAllLines(OUTBOX, StandardCharsets.UTF_8).stream()
                .filter(l -> l.contains("\"phone\":\"" + phone + "\"")).toList();
        assertThat(lines).isNotEmpty();
        return field(lines.getLast(), "code");
    }

    private static Path createOutbox() {
        try {
            Path file = Files.createTempFile("component-f12x-outbox-", ".jsonl");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
