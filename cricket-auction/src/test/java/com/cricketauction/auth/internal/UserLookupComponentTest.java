package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserRegistered;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.auth.internal.InputValidator.ValidVerification;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Component tests for FEAT-022: HTTP user lookup, final_log masking and events, public {@link UserDirectory}
 * (including {@code phoneMasked}), and {@link UserRegistered} after-commit/no-duplicate/no-rollback delivery.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, UserLookupComponentTest.EventCaptureConfig.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class UserLookupComponentTest {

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

    @Autowired
    UserDirectory userDirectory;

    @Autowired
    OtpService otpService;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    UserRegisteredProbe probe;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void resetProbe() {
        probe.clear();
    }

    @Test
    void lookupReturnsNamesMasksPhoneInFinalLogAndHasNoRateLimit(CapturedOutput output) throws Exception {
        String callerPhone = "9822200001";
        String raviPhone = "9822200002";
        String sureshPhone = "9822200003";
        String unverifiedPhone = "9822200004";
        String neverSeenPhone = "9822200099";

        String token = registerAndVerify("Caller", "One", callerPhone);
        registerAndVerify("Ravi", "Kumar", raviPhone);
        registerAndVerify("Suresh", null, sureshPhone);

        // AC-1 & AC-7: found with first and last name, no extra keys
        HttpResponse<String> found = get("/api/v1/users/lookup?phone=" + raviPhone, "req-lk-1", token);
        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(found.body()).isEqualTo("{\"firstName\":\"Ravi\",\"lastName\":\"Kumar\"}");

        // AC-2: no last name -> explicit null
        HttpResponse<String> noLast = get("/api/v1/users/lookup?phone=" + sureshPhone, "req-lk-2", token);
        assertThat(noLast.statusCode()).isEqualTo(200);
        assertThat(noLast.body()).isEqualTo("{\"firstName\":\"Suresh\",\"lastName\":null}");

        // AC-4: caller's own number is found like any other
        HttpResponse<String> own = get("/api/v1/users/lookup?phone=" + callerPhone, "req-lk-3", token);
        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(own.body()).isEqualTo("{\"firstName\":\"Caller\",\"lastName\":\"One\"}");

        // AC-3: unregistered -> 404; pending /auth/register without verify -> still 404; after verify -> 200
        HttpResponse<String> unknown = get("/api/v1/users/lookup?phone=" + neverSeenPhone, "req-lk-4", token);
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(unknown.body())
                .contains("\"type\":\"https://cricketauction.dev/problems/phone-not-registered\"")
                .contains("\"detail\":\"No registered user has this mobile number.\"")
                .contains("\"errorCode\":\"PHONE_NOT_REGISTERED\"")
                .contains("\"requestId\":\"req-lk-4\"");

        String challengeId = requestRegister("Usha", "Rao", unverifiedPhone);
        HttpResponse<String> beforeVerify = get("/api/v1/users/lookup?phone=" + unverifiedPhone, "req-lk-5", token);
        assertThat(beforeVerify.statusCode()).isEqualTo(404);
        assertThat(beforeVerify.body()).contains("\"errorCode\":\"PHONE_NOT_REGISTERED\"");

        verifyRegister(challengeId, lastOutboxCode(unverifiedPhone));
        HttpResponse<String> afterVerify = get("/api/v1/users/lookup?phone=" + unverifiedPhone, "req-lk-6", token);
        assertThat(afterVerify.statusCode()).isEqualTo(200);
        assertThat(afterVerify.body()).isEqualTo("{\"firstName\":\"Usha\",\"lastName\":\"Rao\"}");

        // AC-8: 30 lookups in quick succession -> no 429
        for (int i = 0; i < 30; i++) {
            String p = String.format("982221%04d", i);
            HttpResponse<String> res = get("/api/v1/users/lookup?phone=" + p, "req-lk-burst-" + i, token);
            assertThat(res.statusCode()).isEqualTo(404);
        }

        // BR-6: final_log records user.lookup found=true/false and never exposes raw phones
        List<String> lookupLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"") && l.contains("/api/v1/users/lookup"))
                .toList();
        assertThat(lookupLogs).anyMatch(l -> l.contains("req-lk-1")
                && l.contains("\"name\":\"user.lookup\"") && l.contains("found=true"));
        assertThat(lookupLogs).anyMatch(l -> l.contains("req-lk-4")
                && l.contains("\"name\":\"user.lookup\"") && l.contains("found=false"));
        assertThat(lookupLogs).allSatisfy(l -> assertThat(l)
                .doesNotContain(raviPhone)
                .doesNotContain(sureshPhone)
                .doesNotContain(callerPhone)
                .doesNotContain(unverifiedPhone)
                .doesNotContain(neverSeenPhone));
    }

    @Test
    void userDirectoryExposesSummariesWithPhoneMasked() {
        long id1 = insertUser("+919833300001", "Anil", "Kumble");
        long id2 = insertUser("+919833300002", "Kapil", null);

        assertThat(userDirectory.findByPhone("+919833300001"))
                .contains(new UserSummary(id1, "Anil", "Kumble", "98******01"));
        assertThat(userDirectory.findById(id2))
                .contains(new UserSummary(id2, "Kapil", null, "98******02"));

        Map<Long, UserSummary> batch = userDirectory.findByIds(List.of(id1, id2, 999_999L));
        assertThat(batch).containsOnly(
                Map.entry(id1, new UserSummary(id1, "Anil", "Kumble", "98******01")),
                Map.entry(id2, new UserSummary(id2, "Kapil", null, "98******02")));
    }

    @Test
    void userRegisteredFiresOnceAfterCommitNotForKnownUserAndNotOnRollback() throws Exception {
        // 1. New registration commits -> event delivered once AFTER_COMMIT with committed row visible
        String newPhone = "9844400001";
        registerAndVerify("Virat", "Kohli", newPhone);

        Long newUserId = jdbc.sql("select id from auth_user where phone_e164 = :p")
                .param("p", "+91" + newPhone).query(Long.class).single();
        assertThat(probe.events()).singleElement().satisfies(recorded -> {
            assertThat(recorded.event()).isEqualTo(new UserRegistered(newUserId, "+91" + newPhone));
            assertThat(recorded.committedUserVisible()).isTrue();
        });

        // 2. Known number going through /auth/register/verify -> login (200), no event published
        probe.clear();
        String existingPhone = "9844400002";
        insertUser("+91" + existingPhone, "Rohit", "Sharma");
        String knownChallenge = requestRegister("Different", "Name", existingPhone);
        HttpResponse<String> knownVerify = verifyRegister(knownChallenge, lastOutboxCode(existingPhone));
        assertThat(knownVerify.statusCode()).isEqualTo(200);
        assertThat(probe.events()).isEmpty();

        // 3. Transaction rolls back -> AFTER_COMMIT listener never fires and no user row is committed
        probe.clear();
        String rollbackPhone = "9844400003";
        String rollbackChallenge = requestRegister("Rahul", "Dravid", rollbackPhone);
        String rollbackCode = lastOutboxCode(rollbackPhone);
        TransactionTemplate outerTx = new TransactionTemplate(txManager);
        outerTx.executeWithoutResult(status -> {
            otpService.verifyRegistration(new ValidVerification(UUID.fromString(rollbackChallenge), rollbackCode));
            status.setRollbackOnly();
        });

        assertThat(probe.events()).isEmpty();
        assertThat(jdbc.sql("select count(*) from auth_user where phone_e164 = :p")
                .param("p", "+91" + rollbackPhone).query(Long.class).single()).isZero();
    }

    private long insertUser(String phoneE164, String firstName, String lastName) {
        return jdbc.sql("insert into auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "values (:p, :f, :l, now(), now()) returning id")
                .param("p", phoneE164).param("f", firstName).param("l", lastName)
                .query(Long.class).single();
    }

    private String registerAndVerify(String firstName, String lastName, String phone) throws Exception {
        String challengeId = requestRegister(firstName, lastName, phone);
        HttpResponse<String> verify = verifyRegister(challengeId, lastOutboxCode(phone));
        assertThat(verify.statusCode()).isEqualTo(201);
        return field(verify.body(), "accessToken");
    }

    private String requestRegister(String firstName, String lastName, String phone) throws Exception {
        String body = lastName == null
                ? "{\"firstName\":\"" + firstName + "\",\"phone\":\"" + phone + "\"}"
                : "{\"firstName\":\"" + firstName + "\",\"lastName\":\"" + lastName + "\",\"phone\":\"" + phone + "\"}";
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/auth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(202);
        return field(res.body(), "challengeId");
    }

    private HttpResponse<String> verifyRegister(String challengeId, String code) throws Exception {
        return http.send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/auth/register/verify"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String requestId, String bearerToken) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Request-Id", requestId)
                .GET();
        if (bearerToken != null) {
            req.header("Authorization", "Bearer " + bearerToken);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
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
            Path file = Files.createTempFile("user-lookup-component-outbox-", ".jsonl");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    record RecordedEvent(UserRegistered event, boolean committedUserVisible) {
    }

    static class UserRegisteredProbe {

        private final JdbcClient jdbc;
        private final TransactionTemplate requiresNew;
        private final List<RecordedEvent> events = new CopyOnWriteArrayList<>();

        UserRegisteredProbe(JdbcClient jdbc, PlatformTransactionManager txManager) {
            this.jdbc = jdbc;
            this.requiresNew = new TransactionTemplate(txManager);
            this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        void onUserRegistered(UserRegistered event) {
            boolean visible = Boolean.TRUE.equals(requiresNew.execute(s -> jdbc
                    .sql("select exists(select 1 from auth_user where id = :id and phone_e164 = :p)")
                    .param("id", event.userId()).param("p", event.phoneE164())
                    .query(Boolean.class).single()));
            events.add(new RecordedEvent(event, visible));
        }

        List<RecordedEvent> events() {
            return List.copyOf(events);
        }

        void clear() {
            events.clear();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EventCaptureConfig {

        @Bean
        UserRegisteredProbe userRegisteredProbe(JdbcClient jdbc, PlatformTransactionManager txManager) {
            return new UserRegisteredProbe(jdbc, txManager);
        }
    }
}
