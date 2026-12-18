package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test of FEAT-029 over real HTTP on PostgreSQL: guest session, token claim, {@code GET /me},
 * refresh and logout, the per-IP and lookup limits, the guest auction limit, the clean-up and the table
 * constraints. The functional tests of the tester cover the full AC matrix.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class GuestSessionComponentTest {

    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");
    private static final AtomicInteger IPS = new AtomicInteger(1);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.auth.guest.lookups-per-day", () -> "3");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    GuestCleanupJob cleanup;

    private final HttpClient http = HttpClient.newHttpClient();

    record Guest(long id, String accessToken, String refreshToken) {
    }

    // ------------------------------------------------------------ AC-1, AC-7, BR-5

    @Test
    void aGuestGetsTokensWithTheGuestClaimAndMeShowsNoPhone(CapturedOutput output) throws Exception {
        HttpResponse<String> created = post("/api/v1/auth/guest", nextIp(), "{\"firstName\":\"Ravi\"}", null);

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("\"guest\":true").contains("\"tokenType\":\"Bearer\"")
                .contains("\"firstName\":\"Ravi\"").contains("\"lastName\":null");
        String access = field(created.body(), "accessToken");
        String refresh = field(created.body(), "refreshToken");
        assertThat(claims(access)).contains("\"guest\":true").contains("AUCTIONEER");

        HttpResponse<String> me = get("/api/v1/me", access);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("\"guest\":true").contains("\"phone\":null").contains("\"firstName\":\"Ravi\"");

        // the row is a GUEST without a phone
        long id = Long.parseLong(claimSubject(access));
        assertThat(jdbc.sql("select kind from auth_user where id = :id").param("id", id).query(String.class).single())
                .isEqualTo("GUEST");

        // refresh keeps the guest claim; logout ends the session
        HttpResponse<String> refreshed = post("/api/v1/auth/refresh", null,
                "{\"refreshToken\":\"" + refresh + "\"}", null);
        assertThat(refreshed.statusCode()).isEqualTo(200);
        String access2 = field(refreshed.body(), "accessToken");
        String refresh2 = field(refreshed.body(), "refreshToken");
        assertThat(claims(access2)).contains("\"guest\":true");
        assertThat(post("/api/v1/auth/logout", null, "{\"refreshToken\":\"" + refresh2 + "\"}", access2).statusCode())
                .isEqualTo(204);
        assertThat(post("/api/v1/auth/refresh", null, "{\"refreshToken\":\"" + refresh2 + "\"}", null).statusCode())
                .isEqualTo(401);

        // tokens never reach the logs
        assertThat(output.getOut()).doesNotContain(access).doesNotContain(refresh).doesNotContain(access2)
                .doesNotContain(refresh2);
    }

    @Test
    void aBadTokenOnTheGuestEndpointIsIgnoredAndBadNamesAre422() throws Exception {
        String ip = nextIp();
        assertThat(post("/api/v1/auth/guest", ip, "{\"firstName\":\"Ravi\"}", "not-a-jwt").statusCode())
                .isEqualTo(201);
        HttpResponse<String> bad = post("/api/v1/auth/guest", ip, "{\"firstName\":\"\",\"lastName\":7}", null);
        assertThat(bad.statusCode()).isEqualTo(422);
        assertThat(bad.body()).contains("VALIDATION_FAILED").contains("firstName").contains("lastName");
    }

    // ------------------------------------------------------------ AC-5

    @Test
    void theSixthGuestSessionFromOneIpTodayIs429() throws Exception {
        String ip = nextIp();
        for (int i = 0; i < 5; i++) {
            assertThat(post("/api/v1/auth/guest", ip, "{\"firstName\":\"Ravi\"}", null).statusCode()).isEqualTo(201);
        }
        HttpResponse<String> sixth = post("/api/v1/auth/guest", ip, "{\"firstName\":\"Ravi\"}", null);

        assertThat(sixth.statusCode()).isEqualTo(429);
        assertThat(sixth.body()).contains("\"errorCode\":\"GUEST_RATE_LIMITED\"");
        assertThat(sixth.headers().firstValue("Retry-After")).isPresent();
        // another IP is not affected
        assertThat(post("/api/v1/auth/guest", nextIp(), "{\"firstName\":\"Ravi\"}", null).statusCode()).isEqualTo(201);
    }

    // ------------------------------------------------------------ AC-2, AC-3, AC-4

    @Test
    void aGuestOwnsOneAuctionThatIsNotCompleted() throws Exception {
        Guest guest = newGuest();

        HttpResponse<String> first = postJson("/api/v1/auctions", auctionJson("Guest Cup"), guest.accessToken());
        assertThat(first.statusCode()).isEqualTo(201);
        String publicId = field(first.body(), "id");

        HttpResponse<String> second = postJson("/api/v1/auctions", auctionJson("Second Cup"), guest.accessToken());
        assertThat(second.statusCode()).isEqualTo(409);
        assertThat(second.body()).contains("\"errorCode\":\"GUEST_AUCTION_LIMIT\"");

        jdbc.sql("update auction_auction set status = 'COMPLETED', started_at = now() - interval '2 hours', "
                        + "completed_at = now() - interval '1 hour' where public_id = :id")
                .param("id", publicId).update();
        assertThat(postJson("/api/v1/auctions", auctionJson("Third Cup"), guest.accessToken()).statusCode())
                .isEqualTo(201);
    }

    // ------------------------------------------------------------ AC-6 (limit lowered to 3 here)

    @Test
    void aGuestsPhoneLookupsAreLimitedPerDay() throws Exception {
        Guest guest = newGuest();
        for (int i = 0; i < 3; i++) {
            // found or not, every lookup counts
            assertThat(get("/api/v1/users/lookup?phone=699999990" + i, guest.accessToken()).statusCode())
                    .isIn(200, 404);
        }
        HttpResponse<String> limited = get("/api/v1/users/lookup?phone=6999999909", guest.accessToken());
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.body()).contains("\"errorCode\":\"LOOKUP_RATE_LIMITED\"");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(jdbc.sql("select count(*) from auth_guest_lookup where user_id = :id").param("id", guest.id())
                .query(Integer.class).single()).isEqualTo(3);
    }

    // ------------------------------------------------------------ BR-6

    @Test
    void theCleanUpDeletesInactiveGuestsWithoutAnAuctionOnly() throws Exception {
        Guest idle = newGuest();
        Guest owner = newGuest();
        Guest active = newGuest();
        assertThat(postJson("/api/v1/auctions", auctionJson("Kept Cup"), owner.accessToken()).statusCode())
                .isEqualTo(201);
        Timestamp old = Timestamp.from(Instant.now().minus(Duration.ofDays(31)));
        for (Guest g : new Guest[] {idle, owner, active}) {
            jdbc.sql("update auth_user set created_at = :old, last_login_at = :old where id = :id")
                    .param("old", old).param("id", g.id()).update();
            jdbc.sql("update auth_refresh_token set created_at = :old, last_used_at = :old where user_id = :id")
                    .param("old", old).param("id", g.id()).update();
        }
        // the active guest refreshed recently
        jdbc.sql("update auth_refresh_token set last_used_at = now() where user_id = :id")
                .param("id", active.id()).update();

        cleanup.run();

        assertThat(exists(idle.id())).isFalse();
        assertThat(exists(owner.id())).isTrue();
        assertThat(exists(active.id())).isTrue();
        assertThat(jdbc.sql("select count(*) from auth_refresh_token where user_id = :id").param("id", idle.id())
                .query(Integer.class).single()).isZero();
    }

    // ------------------------------------------------------------ table constraints

    @Test
    void onlyAGuestHasNoPhoneAndAGuestNeverHasOne() {
        Timestamp now = Timestamp.from(Instant.now());
        assertThatThrownBy(() -> jdbc.sql("insert into auth_user(kind, phone_e164, first_name, created_at, "
                        + "last_login_at) values ('REGISTERED', null, 'Ravi', :now, :now)").param("now", now).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("insert into auth_user(kind, phone_e164, first_name, created_at, "
                        + "last_login_at) values ('GUEST', '+919000000099', 'Ravi', :now, :now)").param("now", now)
                .update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("insert into auth_user(phone_e164, first_name, created_at, "
                        + "last_login_at) values (null, 'Ravi', :now, :now)").param("now", now).update())
                .as("an insert without kind is REGISTERED and still needs a phone")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ------------------------------------------------------------ helpers

    private Guest newGuest() throws Exception {
        HttpResponse<String> created = post("/api/v1/auth/guest", nextIp(), "{\"firstName\":\"Ravi\"}", null);
        assertThat(created.statusCode()).isEqualTo(201);
        String access = field(created.body(), "accessToken");
        return new Guest(Long.parseLong(claimSubject(access)), access, field(created.body(), "refreshToken"));
    }

    private boolean exists(long id) {
        return jdbc.sql("select exists(select 1 from auth_user where id = :id)").param("id", id)
                .query(Boolean.class).single();
    }

    private static String nextIp() {
        int n = IPS.getAndIncrement();
        return "198.51.100." + n;
    }

    private static String auctionJson(String name) {
        String start = Instant.now().plus(Duration.ofDays(10)).truncatedTo(ChronoUnit.SECONDS).toString();
        return """
                {"name":"%s","scheduledStartAt":"%s","budgetPerTeam":100000,"minPlayersPerTeam":11,
                 "maxPlayersPerTeam":15,"minBid":1000,"bidIncrement":500}
                """.formatted(name, start);
    }

    private HttpResponse<String> post(String path, String ip, String json, String bearer) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (ip != null) {
            request.header("X-Forwarded-For", ip);
        }
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, String json, String bearer) throws Exception {
        return post(path, null, json, bearer);
    }

    private HttpResponse<String> get(String path, String bearer) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + bearer).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile(STRING_FIELD.pattern().formatted(name)).matcher(json);
        assertThat(m.find()).as("field %s in %s", name, json).isTrue();
        return m.group(1);
    }

    private static String claims(String jwt) {
        return new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
    }

    private static String claimSubject(String jwt) {
        return field(claims(jwt), "sub");
    }
}
