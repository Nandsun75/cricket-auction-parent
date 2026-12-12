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
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test of FEAT-001: real migrations on PostgreSQL, the whole register flow over HTTP with the
 * fake provider, and the logging rules (BR-13). The functional tests of the tester cover the full AC matrix.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class AuthRegistrationComponentTest {

    private static final Path OUTBOX = createOutbox();
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.fake.outbox-file", () -> OUTBOX.toString());
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void registerThenVerifyCreatesTheAccountAndALaterRegistrationIsALogin(CapturedOutput output) throws Exception {
        String phone = "9811100001";

        HttpResponse<String> register = post("/api/v1/auth/register", "req-reg-1",
                "{\"firstName\":\"Ravi\",\"lastName\":\"Kumar\",\"phone\":\"" + phone + "\"}");
        assertThat(register.statusCode()).isEqualTo(202);
        String challengeId = field(register.body(), "challengeId");
        assertThat(register.body()).contains("\"expiresIn\":300").contains("\"resendAfter\":30");
        String code = lastOutboxCode(phone);
        assertThat(register.body()).doesNotContain(code);

        HttpResponse<String> verify = post("/api/v1/auth/register/verify", "req-ver-1",
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(verify.statusCode()).isEqualTo(201);
        assertThat(verify.body()).contains("\"tokenType\":\"Bearer\"").contains("\"expiresIn\":900")
                .contains("\"firstName\":\"Ravi\"").contains("\"lastName\":\"Kumar\"");

        assertThat(jdbc.sql("select count(*) from auth_user where phone_e164 = :p").param("p", "+91" + phone)
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from auth_refresh_token").query(Long.class).single()).isPositive();
        assertThat(jdbc.sql("select outcome from auth_otp_request where id = cast(:id as uuid)")
                .param("id", challengeId).query(String.class).single()).isEqualTo("SENT");

        // a second request inside the resend wait is refused
        HttpResponse<String> again = post("/api/v1/auth/register", "req-reg-2",
                "{\"firstName\":\"Asha\",\"lastName\":\"Rao\",\"phone\":\"" + phone + "\"}");
        assertThat(again.statusCode()).isEqualTo(429); // resend wait still running
        assertThat(again.headers().firstValue("Retry-After")).isPresent();

        // logs: one final_log per request, events present, phone and code never in them
        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(line -> line.contains("\"logType\":\"final_log\"")).toList();
        assertThat(finalLogs).anyMatch(l -> l.contains("req-reg-1") && l.contains("otp.requested"));
        assertThat(finalLogs).anyMatch(l -> l.contains("req-ver-1") && l.contains("user.registered"));
        assertThat(finalLogs).allSatisfy(l -> assertThat(l).doesNotContain(phone).doesNotContain("\"" + code + "\""));
    }

    @Test
    void wrongCodeCountsDownTheTriesAndAFailedTryIsStored() throws Exception {
        String phone = "9811100002";
        String challengeId = field(post("/api/v1/auth/register", "req-w-1",
                "{\"firstName\":\"Ravi\",\"phone\":\"" + phone + "\"}").body(), "challengeId");
        String code = lastOutboxCode(phone);
        String wrong = "000000".equals(code) ? "111111" : "000000";

        HttpResponse<String> first = post("/api/v1/auth/register/verify", "req-w-2",
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + wrong + "\"}");

        assertThat(first.statusCode()).isEqualTo(401);
        assertThat(first.body()).contains("\"errorCode\":\"INVALID_OTP\"").contains("\"attemptsLeft\":2");
        assertThat(jdbc.sql("select attempts from auth_otp_request where id = cast(:id as uuid)")
                .param("id", challengeId).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void invalidPhoneIsRejectedWithoutStoringAnything() throws Exception {
        long before = jdbc.sql("select count(*) from auth_otp_request").query(Long.class).single();

        HttpResponse<String> response = post("/api/v1/auth/register", "req-bad-1",
                "{\"firstName\":\"Ravi\",\"phone\":\"+919811100003\"}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"errorCode\":\"INVALID_PHONE_NUMBER\"").contains("requestId");
        assertThat(jdbc.sql("select count(*) from auth_otp_request").query(Long.class).single()).isEqualTo(before);
    }

    @Test
    void unreadableBodiesAreValidationFailedWithoutFieldErrors() throws Exception {
        for (String path : List.of("/api/v1/auth/register", "/api/v1/auth/register/verify")) {
            for (String body : List.of("{\"phone\": \"98765", "", "null", "[]", "\"abc\"", "5")) {
                HttpResponse<String> response = post(path, "req-u-" + path.length(), body);
                assertThat(response.statusCode()).as(path + " " + body).isEqualTo(400);
                assertThat(response.body()).contains("\"errorCode\":\"VALIDATION_FAILED\"").contains("requestId")
                        .doesNotContain("fieldErrors");
            }
        }
    }

    @Test
    void badBearerTokensAreIgnoredOnThePublicAuthEndpoints() throws Exception {
        int n = 20;
        for (String auth : List.of("Bearer abc.def.ghi", "Bearer ", "Bearer x", "Basic Zm9vOmJhcg==")) {
            String phone = "98111" + (10000 + n++);
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + port + "/api/v1/auth/register"))
                    .header("Content-Type", "application/json").header("Authorization", auth)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"firstName\":\"Ravi\",\"phone\":\"" + phone + "\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(auth).isEqualTo(202);
        }
    }

    @Test
    void protectedEndpointsStillRejectABadToken() throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/auctions"))
                .header("Authorization", "Bearer abc.def.ghi").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void jsonNumbersAreNotCoercedToStrings() throws Exception {
        HttpResponse<String> phoneNumber = post("/api/v1/auth/register", "req-n-1",
                "{\"firstName\":\"Ravi\",\"phone\":9811100009}");
        assertThat(phoneNumber.statusCode()).isEqualTo(400);
        assertThat(phoneNumber.body()).contains("INVALID_PHONE_NUMBER");

        HttpResponse<String> nameArray = post("/api/v1/auth/register", "req-n-2",
                "{\"firstName\":[\"Ravi\"],\"phone\":9811100009}");
        assertThat(nameArray.body()).contains("VALIDATION_FAILED").contains("firstName").contains("phone");

        String phone = "9811100010";
        String challengeId = field(post("/api/v1/auth/register", "req-n-3",
                "{\"firstName\":\"Ravi\",\"phone\":\"" + phone + "\"}").body(), "challengeId");
        String code = lastOutboxCode(phone);
        HttpResponse<String> codeNumber = post("/api/v1/auth/register/verify", "req-n-4",
                "{\"challengeId\":\"" + challengeId + "\",\"code\":123456}"); // a fixed number: the real code may start with 0, which is not valid JSON
        assertThat(codeNumber.statusCode()).isEqualTo(400);
        assertThat(codeNumber.body()).contains("VALIDATION_FAILED").contains("code");
        assertThat(post("/api/v1/auth/register/verify", "req-n-5",
                "{\"challengeId\":\"" + challengeId.toUpperCase() + "\",\"code\":\"" + code + "\"}")
                .statusCode()).isEqualTo(201);
    }

    @Test
    void loginOfARegisteredNumberIssuesASessionAndAnUnknownNumberIsToldToRegister() throws Exception {
        String phone = "9811100040";
        jdbc.sql("insert into auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                + "values (:p, 'Ravi', 'Kumar', now(), now() - interval '1 day')")
                .param("p", "+91" + phone).update();

        HttpResponse<String> unknown = post("/api/v1/auth/login", "req-l-1", "{\"phone\":\"9811100041\"}");
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(unknown.body()).contains("\"errorCode\":\"PHONE_NOT_REGISTERED\"").contains("requestId");
        assertThat(jdbc.sql("select outcome from auth_otp_request where phone_e164 = '+919811100041'")
                .query(String.class).single()).isEqualTo("NOT_REGISTERED");

        HttpResponse<String> login = post("/api/v1/auth/login", "req-l-2", "{\"phone\":\"" + phone + "\"}");
        assertThat(login.statusCode()).isEqualTo(202);
        String challengeId = field(login.body(), "challengeId");
        String code = lastOutboxCode(phone);

        HttpResponse<String> crossFlow = post("/api/v1/auth/register/verify", "req-l-3",
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(crossFlow.statusCode()).isEqualTo(401);
        assertThat(crossFlow.body()).contains("OTP_EXPIRED");

        HttpResponse<String> verify = post("/api/v1/auth/login/verify", "req-l-4",
                "{\"challengeId\":\"" + challengeId.toUpperCase() + "\",\"code\":\"" + code + "\",\"city\":\"X\"}");
        assertThat(verify.statusCode()).isEqualTo(200);
        assertThat(verify.body()).contains("\"tokenType\":\"Bearer\"").contains("\"firstName\":\"Ravi\"")
                .contains("\"lastName\":\"Kumar\"");
        assertThat(jdbc.sql("select last_login_at > now() - interval '1 hour' from auth_user where phone_e164 = :p")
                .param("p", "+91" + phone).query(Boolean.class).single()).isTrue();
    }

    @Test
    void loginRejectsTheOldUsernameBodyAndUnreadableBodies() throws Exception {
        HttpResponse<String> old = post("/api/v1/auth/login", "req-l-5", "{\"username\":\"ravi\",\"password\":\"pw\"}");
        assertThat(old.statusCode()).isEqualTo(400);
        assertThat(old.body()).contains("INVALID_PHONE_NUMBER");
        assertThat(post("/api/v1/auth/login", "req-l-6", "{\"phone\":9811100042}").body())
                .contains("INVALID_PHONE_NUMBER");
        for (String body : List.of("{\"phone\": \"98", "", "null", "[]")) {
            HttpResponse<String> response = post("/api/v1/auth/login", "req-l-7", body);
            assertThat(response.statusCode()).as(body).isEqualTo(400);
            assertThat(response.body()).contains("VALIDATION_FAILED").doesNotContain("fieldErrors");
        }
        HttpResponse<String> empty = post("/api/v1/auth/login/verify", "req-l-8", "{}");
        assertThat(empty.body()).contains("VALIDATION_FAILED").contains("challengeId").contains("code");
    }

    private HttpResponse<String> post(String path, String requestId, String json) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", requestId)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build(), HttpResponse.BodyHandlers.ofString());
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
            Path file = Files.createTempFile("component-fake-otp-outbox-", ".jsonl");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
