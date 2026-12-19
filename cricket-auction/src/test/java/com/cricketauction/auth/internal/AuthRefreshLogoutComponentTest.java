package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test of FEAT-012: rotation, the 60 s grace, logout and the access-token checks over
 * real HTTP on PostgreSQL. Lifetimes shortened by configuration are covered by
 * {@link AuthRefreshExpiryComponentTest}. The functional tests of the tester cover the full AC matrix.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class AuthRefreshLogoutComponentTest {

    private static final Path OUTBOX = createOutbox();
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.fake.outbox-file", () -> OUTBOX.toString());
        // several tests open a second session of a number seconds after registering it; AC-5 registers 20 numbers
        registry.add("app.security.otp.resend-wait", () -> "0s");
        registry.add("app.security.otp.per-ip.hourly", () -> "500");
        registry.add("app.security.otp.per-number.hourly", () -> "500");
        registry.add("app.security.otp.per-number.daily", () -> "500");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Value("${app.security.jwt.secret}")
    String jwtSecret;

    private final HttpClient http = HttpClient.newHttpClient();
    private static int phones = 0;
    private static int requests = 0;

    record Session(String accessToken, String refreshToken) {
    }

    // ------------------------------------------------------------- refresh (AC-1, AC-2)

    @Test
    void refreshRotatesThePairAndReissuesTheSameClaimsWithoutACity(CapturedOutput output) throws Exception {
        String phone = nextPhone();
        Session first = newSession(phone);
        long userId = userId(phone);

        HttpResponse<String> refresh = post("/api/v1/auth/refresh", nextRequest(),
                "{\"refreshToken\":\"" + first.refreshToken() + "\",\"city\":\"Mumbai\"}");

        assertThat(refresh.statusCode()).isEqualTo(200);
        assertThat(refresh.body()).contains("\"tokenType\":\"Bearer\"").contains("\"expiresIn\":900");
        assertThat(refresh.body()).doesNotContain("firstName").doesNotContain("lastName").doesNotContain("Mumbai");
        String secondAccess = field(refresh.body(), "accessToken");
        String secondRefresh = field(refresh.body(), "refreshToken");
        assertThat(secondRefresh).isNotEqualTo(first.refreshToken());

        assertThat(jwtClaims(first.accessToken())).contains("\"sub\":\"" + userId + "\"").contains("AUCTIONEER");
        assertThat(jwtClaims(secondAccess)).contains("\"sub\":\"" + userId + "\"").contains("AUCTIONEER")
                .doesNotContain("city");

        // AC-2: the chain continues with the rotated token
        HttpResponse<String> chain = post("/api/v1/auth/refresh", nextRequest(),
                "{\"refreshToken\":\"" + secondRefresh + "\"}");
        assertThat(chain.statusCode()).isEqualTo(200);
        assertThat(field(chain.body(), "refreshToken")).isNotEqualTo(secondRefresh);

        // BR-9: neither token ever appears raw in the logs
        assertThat(output.getOut()).doesNotContain(first.refreshToken()).doesNotContain(secondRefresh)
                .doesNotContain(first.accessToken()).doesNotContain(secondAccess);
    }

    // --------------------------------------------------- the grace window (AC-3, AC-15, AC-16)

    @Test
    void theReplacedTokenWorksOnceMoreWithinTheGraceAndTheLostAnswerDies() throws Exception {
        Session first = newSession(nextPhone());
        String r1 = first.refreshToken();
        String r2 = field(postRefresh(r1).body(), "refreshToken");

        HttpResponse<String> grace = postRefresh(r1);
        assertThat(grace.statusCode()).isEqualTo(200);
        String r2Prime = field(grace.body(), "refreshToken");
        assertThat(r2Prime).isNotEqualTo(r1).isNotEqualTo(r2);

        // AC-3: R2' keeps working
        assertThat(postRefresh(r2Prime).statusCode()).isEqualTo(200);

        // AC-16: R2 matches nothing and revokes nothing; R2' still works
        HttpResponse<String> lost = postRefresh(r2);
        assertThat(lost.statusCode()).isEqualTo(401);
        assertThat(lost.body()).contains("INVALID_REFRESH_TOKEN");
        assertThat(postRefresh(r2Prime).statusCode()).isEqualTo(200);
    }

    @Test
    void aThirdUseOfTheReplacedTokenEndsTheSessionAndIsLoggedAsReuse(CapturedOutput output) throws Exception {
        Session first = newSession(nextPhone());
        String r1 = first.refreshToken();
        postRefresh(r1);
        String r2Prime = field(postRefresh(r1).body(), "refreshToken");

        String requestId = nextRequest();
        HttpResponse<String> third = post("/api/v1/auth/refresh", requestId, "{\"refreshToken\":\"" + r1 + "\"}");

        assertThat(third.statusCode()).isEqualTo(401);
        assertThat(third.body()).contains("INVALID_REFRESH_TOKEN");
        assertThat(postRefresh(r2Prime).statusCode()).as("R2' dies with the session").isEqualTo(401);

        // BR-9: the reuse is a lifecycle event and the tokens stay masked
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(line -> line.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains(requestId) && l.contains("refresh.reuse"));
        assertThat(output.getOut()).doesNotContain(r1).doesNotContain(r2Prime);
    }

    // ------------------------------------------------------------- concurrency (AC-5)

    @Test
    void twoConcurrentRefreshesBothSucceedAndTheSessionSurvives() throws Exception {
        for (int i = 0; i < 20; i++) {
            Session first = newSession(nextPhone());
            CountDownLatch start = new CountDownLatch(1);
            Callable<HttpResponse<String>> call = () -> {
                start.await();
                return postRefresh(first.refreshToken());
            };
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<HttpResponse<String>> one = pool.submit(call);
                Future<HttpResponse<String>> two = pool.submit(call);
                start.countDown();
                HttpResponse<String> r1 = one.get(15, TimeUnit.SECONDS);
                HttpResponse<String> r2 = two.get(15, TimeUnit.SECONDS);
                assertThat(r1.statusCode()).as("iteration " + i).isEqualTo(200);
                assertThat(r2.statusCode()).as("iteration " + i).isEqualTo(200);

                int working = 0;
                for (String token : List.of(field(r1.body(), "refreshToken"), field(r2.body(), "refreshToken"))) {
                    if (postRefresh(token).statusCode() == 200) {
                        working++;
                    }
                }
                assertThat(working).as("iteration " + i).isGreaterThanOrEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ------------------------------------------------------------- invalid input (AC-6)

    @Test
    void unknownOrMalformedTokensAreInvalidAndABlankTokenIsAValidationFailure() throws Exception {
        newSession(nextPhone()); // any state

        String unknown = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[32]).substring(0, 43);
        assertThat(postRefresh(unknown).statusCode()).isEqualTo(401);
        assertThat(postRefresh("abc").statusCode()).isEqualTo(401);

        for (String body : List.of("{}", "{\"refreshToken\":\"\"}", "{\"refreshToken\":\"   \"}")) {
            HttpResponse<String> response = post("/api/v1/auth/refresh", nextRequest(), body);
            assertThat(response.statusCode()).as(body).isEqualTo(400);
            assertThat(response.body()).as(body).contains("VALIDATION_FAILED").contains("refreshToken");
        }
    }

    // ------------------------------------------------------------- logout (AC-8 to AC-11)

    @Test
    void logoutEndsTheSessionAndTheTokenIsRejectedAfterwards() throws Exception {
        Session first = newSession(nextPhone());

        HttpResponse<String> logout = post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + first.refreshToken() + "\"}", first.accessToken());
        assertThat(logout.statusCode()).isEqualTo(204);

        HttpResponse<String> refresh = postRefresh(first.refreshToken());
        assertThat(refresh.statusCode()).isEqualTo(401);
        assertThat(refresh.body()).contains("INVALID_REFRESH_TOKEN");

        // AC-9: the logged-out token is rejected again, with the still-valid access token
        HttpResponse<String> again = post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + first.refreshToken() + "\"}", first.accessToken());
        assertThat(again.statusCode()).isEqualTo(401);
        assertThat(again.body()).contains("INVALID_REFRESH_TOKEN");
    }

    // ------------------------------------------------- FEAT-016: one active session per user

    @Test
    void aNewLoginSignsTheOldPhoneOutAndTheOldPhoneIsToldWhy() throws Exception {
        String phone = nextPhone();
        Session first = newSession(phone);
        Session second = loginSession(phone);
        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());

        HttpResponse<String> old = postRefresh(first.refreshToken());
        assertThat(old.statusCode()).isEqualTo(401);
        assertThat(old.body()).contains("\"errorCode\":\"SESSION_REPLACED\"").contains("requestId")
                .contains("You were signed out because you signed in on another phone.");

        // BR-5/AC-6: logout of the old phone is INVALID_REFRESH_TOKEN and does not touch the new session
        HttpResponse<String> logout = post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + first.refreshToken() + "\"}", first.accessToken());
        assertThat(logout.statusCode()).isEqualTo(401);
        assertThat(logout.body()).contains("INVALID_REFRESH_TOKEN");
        assertThat(postRefresh(second.refreshToken()).statusCode()).isEqualTo(200);

        // exactly one active session, and the old one is labelled NEW_LOGIN
        long userId = userId(phone);
        assertThat(jdbc.sql("select count(*) from auth_refresh_token where user_id = :u and revoked_at is null")
                .param("u", userId).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from auth_refresh_token where user_id = :u "
                + "and revoked_reason = 'NEW_LOGIN'").param("u", userId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theReplacedSessionStaysReplacedAfterMoreLoginsAndTheGraceDoesNotApply() throws Exception {
        String phone = nextPhone();
        Session first = newSession(phone);
        String rotated = field(postRefresh(first.refreshToken()).body(), "refreshToken"); // R1 -> R1'
        loginSession(phone);
        loginSession(phone); // three phones: AC-7

        assertThat(postRefresh(rotated).body()).contains("SESSION_REPLACED");
        assertThat(postRefresh(first.refreshToken()).body()).contains("SESSION_REPLACED"); // inside the 60 s grace
    }

    @Test
    void aLoggedOutSessionKeepsItsReasonWhenALaterLoginHappens() throws Exception {
        String phone = nextPhone();
        Session first = newSession(phone);
        assertThat(post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + first.refreshToken() + "\"}", first.accessToken()).statusCode())
                .isEqualTo(204);

        Session second = loginSession(phone);

        HttpResponse<String> old = postRefresh(first.refreshToken());
        assertThat(old.statusCode()).isEqualTo(401);
        assertThat(old.body()).contains("INVALID_REFRESH_TOKEN");
        assertThat(postRefresh(second.refreshToken()).statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("select revoked_reason from auth_refresh_token where user_id = :u "
                + "and revoked_reason is not null").param("u", userId(phone)).query(String.class).single())
                .isEqualTo("LOGOUT");
    }

    @Test
    void aWrongOrUnusedCodeNeverSignsTheCurrentPhoneOut() throws Exception {
        String phone = nextPhone();
        Session first = newSession(phone);

        String challengeId = field(post("/api/v1/auth/login", nextRequest(), "{\"phone\":\"" + phone + "\"}")
                .body(), "challengeId");
        HttpResponse<String> wrong = post("/api/v1/auth/login/verify", nextRequest(),
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"000000\"}");
        assertThat(wrong.statusCode()).isEqualTo(401);

        assertThat(postRefresh(first.refreshToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void otherUsersSessionsAreNeverTouchedByALogin() throws Exception {
        String phoneU = nextPhone();
        Session u = newSession(phoneU);
        String phoneV = nextPhone();
        Session v = newSession(phoneV);
        loginSession(phoneV);

        assertThat(postRefresh(u.refreshToken()).statusCode()).isEqualTo(200);
        assertThat(postRefresh(v.refreshToken()).body()).contains("SESSION_REPLACED");
    }

    @Test
    void logoutOfAnotherUsersSessionIsRejectedAndLeavesItWorking() throws Exception {
        String userPhone = nextPhone();
        Session user = newSession(userPhone);
        Session attacker = newSession(nextPhone());

        HttpResponse<String> response = post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + user.refreshToken() + "\"}", attacker.accessToken());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("INVALID_REFRESH_TOKEN");
        assertThat(postRefresh(user.refreshToken()).statusCode()).isEqualTo(200);
        assertThat(postRefresh(attacker.refreshToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void logoutNeedsABlankCheckedRefreshToken() throws Exception {
        Session session = newSession(nextPhone());
        for (String body : List.of("{}", "{\"refreshToken\":\"  \"}")) {
            HttpResponse<String> response = post("/api/v1/auth/logout", nextRequest(), body, session.accessToken());
            assertThat(response.statusCode()).as(body).isEqualTo(400);
            assertThat(response.body()).as(body).contains("VALIDATION_FAILED").contains("refreshToken");
        }
        assertThat(postRefresh(session.refreshToken()).statusCode()).isEqualTo(200);
    }

    // ------------------------------------------------------- access-token checks (AC-12, AC-14)

    @Test
    void badAccessTokensAreUnauthenticatedAndLeaveTheSessionWorking() throws Exception {
        Session session = newSession(nextPhone());
        for (String auth : Arrays.asList(null, "Basic Zm9vOmJhcg==", "Bearer not-a-jwt")) {
            HttpResponse<String> response = post("/api/v1/auth/logout", nextRequest(),
                    "{\"refreshToken\":\"" + session.refreshToken() + "\"}", auth);
            assertThat(response.statusCode()).as(String.valueOf(auth)).isEqualTo(401);
            assertThat(response.body()).as(String.valueOf(auth)).contains("\"errorCode\":\"UNAUTHENTICATED\"")
                    .contains("requestId");
        }
        assertThat(postRefresh(session.refreshToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void tamperedAccessTokensAreUnauthenticated() throws Exception {
        String phone = nextPhone();
        Session session = newSession(phone);
        long userId = userId(phone);
        String uri = "http://localhost:" + port + "/api/v1/auth/logout";

        // signed with another key
        byte[] otherKey = "another-test-secret-32-bytes-xxxxxxxx".getBytes(StandardCharsets.UTF_8);
        String otherKeyJwt = signedJwt(otherKey, Long.toString(userId), "cricket-auction",
                Instant.now(), Instant.now().plusSeconds(900));
        assertThat(signedIn(uri, otherKeyJwt, session.refreshToken())).isEqualTo(401);

        // payload altered without re-signing
        String[] parts = session.accessToken().split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String altered = payload.replace("\"sub\":\"" + userId + "\"", "\"sub\":\"999999\"");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(altered.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
        assertThat(signedIn(uri, tampered, session.refreshToken())).isEqualTo(401);

        // correctly signed but with another issuer
        byte[] key = Base64.getDecoder().decode(jwtSecret);
        String otherIssuer = signedJwt(key, Long.toString(userId), "someone-else",
                Instant.now(), Instant.now().plusSeconds(900));
        assertThat(signedIn(uri, otherIssuer, session.refreshToken())).isEqualTo(401);

        // none of this touched the session
        assertThat(postRefresh(session.refreshToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void anExpiredAccessTokenIsUnauthenticated() throws Exception {
        String phone = nextPhone();
        Session session = newSession(phone);
        byte[] key = Base64.getDecoder().decode(jwtSecret);

        // expired far beyond the decoder's 60 s clock skew (BR-7); a short-lived TTL alone is not observable
        String expired = signedJwt(key, Long.toString(userId(phone)), "cricket-auction",
                Instant.now().minusSeconds(600), Instant.now().minusSeconds(90));

        HttpResponse<String> logout = post("/api/v1/auth/logout", nextRequest(),
                "{\"refreshToken\":\"" + session.refreshToken() + "\"}", expired);
        assertThat(logout.statusCode()).isEqualTo(401);
        assertThat(logout.body()).contains("\"errorCode\":\"UNAUTHENTICATED\"").contains("requestId");

        // the logout never happened: the session still refreshes
        assertThat(postRefresh(session.refreshToken()).statusCode()).isEqualTo(200);
    }

    // ------------------------------------------------------------- helpers

    private HttpResponse<String> postRefresh(String refreshToken) throws Exception {
        return post("/api/v1/auth/refresh", nextRequest(), "{\"refreshToken\":\"" + refreshToken + "\"}");
    }

    private int signedIn(String uri, String token, String refreshToken) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(uri))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private String signedJwt(byte[] key, String subject, String issuer, Instant issuedAt, Instant expiresAt) {
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableSecret<>(
                new SecretKeySpec(key, "HmacSHA256")));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).subject(subject)
                .issuedAt(issuedAt).expiresAt(expiresAt)
                .claim("roles", List.of("AUCTIONEER")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    /** The decoded JWT payload, to assert the claims without trusting any library. */
    private static String jwtClaims(String accessToken) {
        String[] parts = accessToken.split("\\.");
        return new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
    }

    private long userId(String phone) {
        return jdbc.sql("select id from auth_user where phone_e164 = :p").param("p", "+91" + phone)
                .query(Long.class).single();
    }

    /** A brand-new session: register with the fake provider, then verify the code. */
    private Session newSession(String phone) throws Exception {
        String challengeId = field(post("/api/v1/auth/register", nextRequest(),
                "{\"firstName\":\"Ravi\",\"phone\":\"" + phone + "\"}").body(), "challengeId");
        String code = lastOutboxCode(phone);
        HttpResponse<String> verify = post("/api/v1/auth/register/verify", nextRequest(),
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(verify.statusCode()).isEqualTo(201);
        return new Session(field(verify.body(), "accessToken"), field(verify.body(), "refreshToken"));
    }

    /** A second session of an already-registered number, via the login flow (FEAT-011). */
    private Session loginSession(String phone) throws Exception {
        String challengeId = field(post("/api/v1/auth/login", nextRequest(),
                "{\"phone\":\"" + phone + "\"}").body(), "challengeId");
        String code = lastOutboxCode(phone);
        HttpResponse<String> verify = post("/api/v1/auth/login/verify", nextRequest(),
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(verify.statusCode()).isEqualTo(200);
        return new Session(field(verify.body(), "accessToken"), field(verify.body(), "refreshToken"));
    }

    private String nextPhone() {
        return "9811101%03d".formatted(phones++);
    }

    private String nextRequest() {
        return "req-f12-" + (requests++);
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
            Path file = Files.createTempFile("component-f12-outbox-", ".jsonl");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
