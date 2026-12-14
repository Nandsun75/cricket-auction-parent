package com.cricketauction.functional;

import static io.restassured.RestAssured.given;

import com.cricketauction.CricketAuctionApplication;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Support layer for functional tests (owned by the functional-tester agent).
 * <p>
 * Starts the whole application on a random port with a real PostgreSQL (Testcontainers) and points
 * RestAssured at it, so tests call the real controllers over HTTP exactly like a client would.
 * Tests are written from the Notion story's acceptance criteria and API contract only: never import or
 * call application classes other than {@link CricketAuctionApplication}.
 * <p>
 * Subclass FunctionalTestBase for the normal setup (shared database, raised per-IP limit and daily cap). Extend this class
 * directly only when a test must set one of those keys itself (a subclass cannot override a key the base already
 * registers). Values from the FEAT-001 design notes: profile {@code test}, fake OTP provider with an outbox file
 * (the only way tests learn an issued code), per-IP limit and daily SMS cap raised so the whole suite can
 * register many users from 127.0.0.1. Everything else keeps its default. Tests that need other values use
 * their own context with {@code @TestPropertySource}.
 * <p>
 * Conventions: class {@code FEATnnn<Name>FT}, one or more tests per AC, tagged
 * {@code @Tag("FEAT-002") @Tag("AC-3")}. Run: {@code ./mvnw -pl cricket-auction verify -DskipUnitTests}.
 */
@SpringBootTest(classes = CricketAuctionApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
// The provider is an inline test property (not a dynamic one) so a subclass can override it (FEAT-013: twilio-verify).
// The outbox path is inline too (fixed name in java.io.tmpdir) so dev-profile contexts can blank it: the fake's
// outbox is refused outside local/test.
@TestPropertySource(properties = {"app.sms.provider=fake", "app.sms.fake.outbox-file=${java.io.tmpdir}/ft-fake-otp-outbox.jsonl"})
public abstract class FunctionalTestSupport {

    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    /** The test context's own JWT secret, so tests can forge correctly-signed tokens with a wrong claim (FEAT-012 AC-14). */
    protected static final String JWT_SECRET = randomSecret();
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Outbox of the fake OTP provider (BR-18), shared by every context of this JVM; tests filter by number. */
    protected static final Path OUTBOX = createOutbox();

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    protected int port;

    @DynamicPropertySource
    static void supportProperties(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.secret", () -> JWT_SECRET);
    }

    @BeforeEach
    void pointRestAssuredAtTheApp() {
        RestAssured.baseURI = "http://localhost";
        RestAssured.port = port;
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    // ---------------------------------------------------------------- helpers (HTTP only)

    protected static final String REGISTER = "/api/v1/auth/register";
    protected static final String VERIFY = "/api/v1/auth/register/verify";

    /** A fresh valid Indian mobile number (10 digits, first digit 6-9). Unique per call. */
    protected static String freshPhone() {
        StringBuilder sb = new StringBuilder();
        sb.append(6 + RANDOM.nextInt(4));
        for (int i = 0; i < 9; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    protected static Map<String, Object> registerBody(String first, String last, Object phone) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", first);
        if (last != null) {
            body.put("lastName", last);
        }
        body.put("phone", phone);
        return body;
    }

    protected static Response postRegister(Object body) {
        return given().contentType(ContentType.JSON).body(body).post(REGISTER);
    }

    protected static Response postRegister(Object body, String forwardedFor) {
        return given().contentType(ContentType.JSON)
                .header("X-Forwarded-For", forwardedFor)
                .body(body)
                .post(REGISTER);
    }

    protected static Response postVerify(Object body) {
        return given().contentType(ContentType.JSON).body(body).post(VERIFY);
    }

    protected static Response verify(String challengeId, String code) {
        return postVerify(Map.of("challengeId", challengeId, "code", code));
    }

    /** Registers (expects 202) and returns the challengeId. */
    protected static String requestCode(String first, String last, String phone) {
        return postRegister(registerBody(first, last, phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
    }

    protected static String requestCode(String phone) {
        return requestCode("Ravi", "Kumar", phone);
    }

    // ---------------------------------------------------------------- FEAT-011 login helpers

    protected static final String LOGIN = "/api/v1/auth/login";
    protected static final String LOGIN_VERIFY = "/api/v1/auth/login/verify";

    protected static Response postLogin(Object body) {
        return given().contentType(ContentType.JSON).body(body).post(LOGIN);
    }

    protected static Response postLogin(Object body, String forwardedFor) {
        return given().contentType(ContentType.JSON)
                .header("X-Forwarded-For", forwardedFor)
                .body(body)
                .post(LOGIN);
    }

    protected static Response postLoginVerify(Object body) {
        return given().contentType(ContentType.JSON).body(body).post(LOGIN_VERIFY);
    }

    protected static Response loginVerify(String challengeId, String code) {
        return postLoginVerify(Map.of("challengeId", challengeId, "code", code));
    }

    /** Registers the number through FEAT-001's endpoints (expects 201) and returns the verify response. */
    protected static Response registerUser(String first, String last, String phone) {
        return verify(requestCode(first, last, phone), latestCode(phone));
    }

    /** POST /login for a registered number, expecting 202; returns the challengeId. */
    protected static String requestLogin(String phone) {
        return postLogin(Map.of("phone", phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
    }

    // ---------------------------------------------------------------- FEAT-012 session helpers

    protected static final String REFRESH = "/api/v1/auth/refresh";
    protected static final String LOGOUT = "/api/v1/auth/logout";

    protected static Response postRefresh(Object body) {
        return given().contentType(ContentType.JSON).body(body).post(REFRESH);
    }

    protected static Response refresh(String refreshToken) {
        return postRefresh(Map.of("refreshToken", refreshToken));
    }

    protected static Response logout(String accessToken, String refreshToken) {
        return given().auth().oauth2(accessToken)
                .contentType(ContentType.JSON)
                .body(Map.of("refreshToken", refreshToken))
                .post(LOGOUT);
    }

    // ---------------------------------------------------------------- FEAT-022 user lookup helpers

    protected static final String USER_LOOKUP = "/api/v1/users/lookup";

    protected static Response lookupUser(String accessToken, String phone) {
        return given().auth().oauth2(accessToken).queryParam("phone", phone).get(USER_LOOKUP);
    }

    protected static Response lookupUserWithoutPhone(String accessToken) {
        return given().auth().oauth2(accessToken).get(USER_LOOKUP);
    }

    /** Opens a second session for an already-registered number: re-register + verify (expects 200). */
    protected static Response secondSession(String phone) {
        String challenge = postRegister(registerBody("Ravi", "Kumar", phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        return verify(challenge, latestCode(phone));
    }

    /** Twilio-stub contexts have no outbox: register (expects 202), then verify any 6-digit code the stub approves. */
    protected static Response registerWithStubbedOtp(String first, String last, String phone) {
        return verify(requestCode(first, last, phone), "123456");
    }

    /** All codes issued for the number so far, oldest first (from the fake-provider outbox). */
    protected static List<String> codesFor(String phone) {
        List<String> codes = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(OUTBOX, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                Claims json = new Claims(line);
                if (phone.equals(json.str("phone"))) {
                    codes.add(json.str("code"));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return codes;
    }

    /** Number of outbox lines in the whole file (all numbers). */
    protected static long outboxLineCount() {
        try {
            return Files.readAllLines(OUTBOX, StandardCharsets.UTF_8).stream()
                    .filter(l -> !l.isBlank())
                    .count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The newest code issued for the number. */
    protected static String latestCode(String phone) {
        List<String> codes = codesFor(phone);
        if (codes.isEmpty()) {
            throw new AssertionError("no code in the outbox for " + phone);
        }
        return codes.get(codes.size() - 1);
    }

    /** A 6-digit code that is not the given right code. */
    protected static String wrongCodeFor(String rightCode) {
        return "000000".equals(rightCode) ? "111111" : "000000";
    }

    /** Decodes the payload of a JWT without checking the signature (claims only). */
    protected static Claims jwtPayload(String jwt) {
        String[] parts = jwt.split("\\.");
        if (parts.length != 3) {
            throw new AssertionError("not a JWT: " + parts.length + " parts");
        }
        return new Claims(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
    }

    protected static Claims jwtHeader(String jwt) {
        String[] parts = jwt.split("\\.");
        return new Claims(new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8));
    }

    /** Minimal reader for flat JSON objects (JWT header/payload, outbox lines); no extra library needed. */
    protected static final class Claims {
        private final String raw;

        Claims(String raw) {
            this.raw = raw;
        }

        public String raw() {
            return raw;
        }

        public boolean has(String key) {
            return raw.contains("\"" + key + "\"");
        }

        public String str(String key) {
            Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(raw);
            return m.find() ? m.group(1) : null;
        }

        public long num(String key) {
            Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?[0-9]+)").matcher(raw);
            if (!m.find()) {
                throw new AssertionError("no numeric claim " + key + " in " + raw);
            }
            return Long.parseLong(m.group(1));
        }

        public List<String> list(String key) {
            Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(raw);
            List<String> out = new ArrayList<>();
            if (m.find()) {
                Matcher item = Pattern.compile("\"([^\"]*)\"").matcher(m.group(1));
                while (item.find()) {
                    out.add(item.group(1));
                }
            }
            return out;
        }
    }

    protected static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static Path createOutbox() {
        try {
            Path file = Path.of(System.getProperty("java.io.tmpdir"), "ft-fake-otp-outbox.jsonl");
            Files.writeString(file, ""); // truncate: the name is fixed (see @TestPropertySource)
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String randomSecret() {
        byte[] key = new byte[48];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }
}
