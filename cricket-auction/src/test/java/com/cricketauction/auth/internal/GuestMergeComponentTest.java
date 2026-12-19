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
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Developer component test of FEAT-030 over real HTTP on PostgreSQL: a guest keeps its auctions when it registers
 * (same user id) or logs in to an existing account (auctions move, guest deleted), the LIVE conflict, and that
 * missing, invalid or ended guest tokens change nothing. The functional tests of the tester cover the full AC
 * matrix.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class GuestMergeComponentTest {

    private static final Path OUTBOX = createOutbox();
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\":\"([^\"]*)\"");
    private static final AtomicInteger IPS = new AtomicInteger(1);
    private static final AtomicInteger PHONES = new AtomicInteger(1);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.sms.fake.outbox-file", () -> OUTBOX.toString());
        // one number registers, then logs in at once in these tests
        registry.add("app.security.otp.resend-wait", () -> "0s");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    record Session(long id, String accessToken, String refreshToken) {
    }

    // ------------------------------------------------------------ AC-1, BR-2, BR-5

    @Test
    void aGuestThatRegistersANewNumberKeepsItsIdAndItsAuction(CapturedOutput output) throws Exception {
        Session guest = newGuest();
        String auction = createAuction(guest.accessToken(), "Guest Cup");
        String phone = nextPhone();

        HttpResponse<String> verified = register(phone, guest.accessToken(), guest.accessToken());

        assertThat(verified.statusCode()).isEqualTo(201);
        Session registered = session(verified.body());
        assertThat(registered.id()).isEqualTo(guest.id());
        assertThat(claims(registered.accessToken())).doesNotContain("\"guest\"");
        assertThat(kind(guest.id())).isEqualTo("REGISTERED");
        assertThat(ownerOf(auction)).isEqualTo(guest.id());
        assertThat(get("/api/v1/auctions", registered.accessToken()).body()).contains(auction);

        HttpResponse<String> me = get("/api/v1/me", registered.accessToken());
        assertThat(me.body()).contains("\"guest\":false").contains("\"firstName\":\"Ravi\"");

        // BR-5: the one-auction guest limit no longer applies
        assertThat(postJson("/api/v1/auctions", auctionJson("Second Cup"), registered.accessToken()).statusCode())
                .isEqualTo(201);

        // the old guest tokens no longer work
        assertThat(get("/api/v1/me", guest.accessToken()).statusCode()).isEqualTo(401);
        assertThat(refresh(guest.refreshToken()).statusCode()).isEqualTo(401);

        assertThat(output.getOut()).doesNotContain(guest.accessToken()).doesNotContain(registered.accessToken());
    }

    @Test
    void theGuestTokenOnTheRequestAloneIsEnough() throws Exception {
        Session guest = newGuest();
        String auction = createAuction(guest.accessToken(), "Request Cup");

        HttpResponse<String> verified = register(nextPhone(), guest.accessToken(), null);

        assertThat(verified.statusCode()).isEqualTo(201);
        assertThat(session(verified.body()).id()).isEqualTo(guest.id());
        assertThat(ownerOf(auction)).isEqualTo(guest.id());
    }

    @Test
    void theGuestTokenOnTheVerifyAloneIsEnough() throws Exception {
        Session guest = newGuest();

        HttpResponse<String> verified = register(nextPhone(), null, guest.accessToken());

        assertThat(verified.statusCode()).isEqualTo(201);
        assertThat(session(verified.body()).id()).isEqualTo(guest.id());
        assertThat(kind(guest.id())).isEqualTo("REGISTERED");
    }

    // ------------------------------------------------------------ AC-2, AC-6, BR-3

    @Test
    void aGuestThatLogsInToAnExistingAccountMovesItsAuctionsAndIsDeleted() throws Exception {
        String phone = nextPhone();
        Session account = session(register(phone, null, null).body());
        String accountAuction = createAuction(account.accessToken(), "Account Cup");
        Session guest = newGuest();
        String guestAuction = createAuction(guest.accessToken(), "Guest Cup");

        HttpResponse<String> verified = login(phone, guest.accessToken(), guest.accessToken());

        assertThat(verified.statusCode()).isEqualTo(200);
        Session loggedIn = session(verified.body());
        assertThat(loggedIn.id()).isEqualTo(account.id());
        assertThat(ownerOf(guestAuction)).isEqualTo(account.id());
        assertThat(ownerOf(accountAuction)).isEqualTo(account.id());
        assertThat(userExists(guest.id())).isFalse();

        // AC-6: the account's auction list shows the guest's auction
        assertThat(get("/api/v1/auctions", loggedIn.accessToken()).body()).contains(guestAuction).contains(accountAuction);

        // the old guest token no longer works, for reads, writes and refresh
        assertThat(get("/api/v1/auctions", guest.accessToken()).statusCode()).isEqualTo(401);
        assertThat(postJson("/api/v1/auctions", auctionJson("Ghost Cup"), guest.accessToken()).statusCode())
                .isEqualTo(401);
        assertThat(refresh(guest.refreshToken()).statusCode()).isEqualTo(401);
    }

    @Test
    void aGuestThatRegistersANumberWithAnAccountIsMergedToo() throws Exception {
        String phone = nextPhone();
        Session account = session(register(phone, null, null).body());
        Session guest = newGuest();
        String guestAuction = createAuction(guest.accessToken(), "Guest Cup");

        HttpResponse<String> verified = register(phone, guest.accessToken(), guest.accessToken());

        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(session(verified.body()).id()).isEqualTo(account.id());
        assertThat(ownerOf(guestAuction)).isEqualTo(account.id());
        assertThat(userExists(guest.id())).isFalse();
    }

    // ------------------------------------------------------------ AC-3, BR-4

    @Test
    void bothOwningALiveAuctionIs409AndNothingChanges() throws Exception {
        String phone = nextPhone();
        Session account = session(register(phone, null, null).body());
        String accountAuction = createAuction(account.accessToken(), "Account Cup");
        Session guest = newGuest();
        String guestAuction = createAuction(guest.accessToken(), "Guest Cup");
        makeLive(accountAuction);
        makeLive(guestAuction);

        HttpResponse<String> verified = login(phone, guest.accessToken(), guest.accessToken());

        assertThat(verified.statusCode()).isEqualTo(409);
        assertThat(verified.body()).contains("\"errorCode\":\"GUEST_MERGE_LIVE_CONFLICT\"");
        assertThat(ownerOf(guestAuction)).isEqualTo(guest.id());
        assertThat(ownerOf(accountAuction)).isEqualTo(account.id());
        assertThat(kind(guest.id())).isEqualTo("GUEST");
        assertThat(statusOf(guestAuction)).isEqualTo("LIVE");
        assertThat(statusOf(accountAuction)).isEqualTo("LIVE");
        // the guest session still works
        assertThat(get("/api/v1/me", guest.accessToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void onlyTheGuestOwningALiveAuctionMergesIt() throws Exception {
        String phone = nextPhone();
        Session account = session(register(phone, null, null).body());
        Session guest = newGuest();
        String guestAuction = createAuction(guest.accessToken(), "Guest Cup");
        makeLive(guestAuction);

        HttpResponse<String> verified = login(phone, guest.accessToken(), guest.accessToken());

        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(ownerOf(guestAuction)).isEqualTo(account.id());
        assertThat(statusOf(guestAuction)).isEqualTo("LIVE");
    }

    // ------------------------------------------------------------ AC-4, AC-5

    @Test
    void invalidEndedOrRegisteredTokensAreIgnored() throws Exception {
        // a malformed token: a plain registration
        HttpResponse<String> plain = register(nextPhone(), "not-a-jwt", "not-a-jwt");
        assertThat(plain.statusCode()).isEqualTo(201);
        Session plainUser = session(plain.body());

        // a registered user's token: a plain login, nothing merged
        String phone = nextPhone();
        Session account = session(register(phone, null, null).body());
        HttpResponse<String> withRegisteredToken = login(phone, plainUser.accessToken(), plainUser.accessToken());
        assertThat(withRegisteredToken.statusCode()).isEqualTo(200);
        assertThat(session(withRegisteredToken.body()).id()).isEqualTo(account.id());
        assertThat(userExists(plainUser.id())).isTrue();

        // the token of a guest that has already been merged: a plain login
        Session guest = newGuest();
        assertThat(login(phone, guest.accessToken(), guest.accessToken()).statusCode()).isEqualTo(200);
        assertThat(userExists(guest.id())).isFalse();
        HttpResponse<String> again = register(nextPhone(), guest.accessToken(), guest.accessToken());
        assertThat(again.statusCode()).isEqualTo(201);
        assertThat(session(again.body()).id()).isNotEqualTo(guest.id());
    }

    // ------------------------------------------------------------ helpers

    private Session newGuest() throws Exception {
        HttpResponse<String> created = post("/api/v1/auth/guest", nextIp(), "{\"firstName\":\"Gita\"}", null);
        assertThat(created.statusCode()).isEqualTo(201);
        return session(created.body());
    }

    private HttpResponse<String> register(String phone, String requestToken, String verifyToken) throws Exception {
        String ip = nextIp();
        HttpResponse<String> requested = post("/api/v1/auth/register", ip,
                "{\"firstName\":\"Ravi\",\"lastName\":\"Kumar\",\"phone\":\"" + phone + "\"}", requestToken);
        assertThat(requested.statusCode()).as(requested.body()).isEqualTo(202);
        return post("/api/v1/auth/register/verify", ip, "{\"challengeId\":\"" + field(requested.body(), "challengeId")
                + "\",\"code\":\"" + lastOutboxCode(phone) + "\"}", verifyToken);
    }

    private HttpResponse<String> login(String phone, String requestToken, String verifyToken) throws Exception {
        String ip = nextIp();
        HttpResponse<String> requested = post("/api/v1/auth/login", ip, "{\"phone\":\"" + phone + "\"}",
                requestToken);
        assertThat(requested.statusCode()).as(requested.body()).isEqualTo(202);
        return post("/api/v1/auth/login/verify", ip, "{\"challengeId\":\"" + field(requested.body(), "challengeId")
                + "\",\"code\":\"" + lastOutboxCode(phone) + "\"}", verifyToken);
    }

    private HttpResponse<String> refresh(String refreshToken) throws Exception {
        return post("/api/v1/auth/refresh", null, "{\"refreshToken\":\"" + refreshToken + "\"}", null);
    }

    private String createAuction(String accessToken, String name) throws Exception {
        HttpResponse<String> created = postJson("/api/v1/auctions", auctionJson(name), accessToken);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return field(created.body(), "id");
    }

    private void makeLive(String publicId) {
        jdbc.sql("update auction_auction set status = 'LIVE', started_at = now() where public_id = :id")
                .param("id", publicId).update();
    }

    private long ownerOf(String publicId) {
        return jdbc.sql("select owner_user_id from auction_auction where public_id = :id").param("id", publicId)
                .query(Long.class).single();
    }

    private String statusOf(String publicId) {
        return jdbc.sql("select status from auction_auction where public_id = :id").param("id", publicId)
                .query(String.class).single();
    }

    private String kind(long userId) {
        return jdbc.sql("select kind from auth_user where id = :id").param("id", userId).query(String.class).single();
    }

    private boolean userExists(long userId) {
        return jdbc.sql("select exists(select 1 from auth_user where id = :id)").param("id", userId)
                .query(Boolean.class).single();
    }

    private static Session session(String body) {
        String access = field(body, "accessToken");
        return new Session(Long.parseLong(field(claims(access), "sub")), access, field(body, "refreshToken"));
    }

    private static String nextIp() {
        int n = IPS.getAndIncrement();
        return "198.51." + (100 + n / 250) + "." + (1 + n % 250);
    }

    private static String nextPhone() {
        return "98130%05d".formatted(PHONES.getAndIncrement());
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

    private static String lastOutboxCode(String phone) throws IOException {
        List<String> lines = Files.readAllLines(OUTBOX, StandardCharsets.UTF_8).stream()
                .filter(l -> l.contains(phone)).toList();
        assertThat(lines).isNotEmpty();
        return field(lines.getLast(), "code");
    }

    private static Path createOutbox() {
        try {
            Path file = Files.createTempFile("component-guest-merge-outbox-", ".jsonl");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
