package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.common.security.JwtProperties;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * FEAT-016 on real PostgreSQL: the partial unique index, the revoke reasons, the clean-up that keeps replaced rows,
 * and two simultaneous logins of one user leaving exactly one active session. Each test creates its own user and
 * commits (the concurrency test needs several connections), so tests do not depend on each other.
 */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, SessionRepository.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SessionRepositorySingleSessionTest {

    private static final String SECRET = "dGVzdC1vbmx5LWp3dC1zZWNyZXQtMzItYnl0ZXMtbG9uZyEhIQ==";
    private static final Instant NOW = Instant.parse("2026-12-19T06:00:00Z");
    private static final Duration LIFETIME = Duration.ofDays(90);

    @Autowired
    SessionRepository sessions;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    PlatformTransactionManager txManager;

    private static int phones = 0;

    private long user() {
        return jdbc.sql("insert into auth_user (phone_e164, first_name, created_at, last_login_at) "
                        + "values (:phone, 'Test', :at, :at) returning id")
                .param("phone", "+9198765%05d".formatted(phones++))
                .param("at", java.sql.Timestamp.from(NOW))
                .query(Long.class).single();
    }

    private long active(long userId) {
        return jdbc.sql("select count(*) from auth_refresh_token where user_id = :u and revoked_at is null")
                .param("u", userId).query(Long.class).single();
    }

    private String reason(long userId, String hash) {
        return jdbc.sql("select revoked_reason from auth_refresh_token where user_id = :u and token_hash = :h")
                .param("u", userId).param("h", hash.getBytes()).query(String.class).optional().orElse(null);
    }

    @Test
    void theDatabaseRefusesASecondActiveSessionOfOneUser() {
        long userId = user();
        sessions.insert(userId, "a".getBytes(), NOW, NOW.plus(LIFETIME));

        assertThatThrownBy(() -> sessions.insert(userId, "b".getBytes(), NOW, NOW.plus(LIFETIME)))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void aNewLoginRevokesTheOthersWithNewLoginAndKeepsTheRowUntilItExpires() {
        long userId = user();
        long other = user();
        sessions.insert(userId, "old".getBytes(), NOW, NOW.plus(LIFETIME));
        sessions.insert(other, "other".getBytes(), NOW, NOW.plus(LIFETIME));

        Instant later = NOW.plusSeconds(60);
        sessions.lockUser(userId);
        sessions.deleteDeadSessions(userId, later);
        assertThat(sessions.revokeOthers(userId, later)).isEqualTo(1);
        sessions.insert(userId, "new".getBytes(), later, later.plus(LIFETIME));

        assertThat(reason(userId, "old")).isEqualTo("NEW_LOGIN");
        assertThat(active(userId)).isEqualTo(1);
        assertThat(active(other)).isEqualTo(1);
        // a later login does not delete the replaced row while it has not expired
        sessions.deleteDeadSessions(userId, later.plusSeconds(60));
        assertThat(reason(userId, "old")).isEqualTo("NEW_LOGIN");
        // only expired rows are deleted
        sessions.deleteDeadSessions(userId, NOW.plus(LIFETIME).plusSeconds(1));
        assertThat(reason(userId, "old")).isNull();
    }

    @Test
    void logoutAndReuseSetTheirReasonAndAreNotRelabelledByANewLogin() {
        long userId = user();
        sessions.insert(userId, "r1".getBytes(), NOW, NOW.plus(LIFETIME));
        assertThat(sessions.revokeActive("r1".getBytes(), userId, NOW)).isEqualTo(1);
        assertThat(reason(userId, "r1")).isEqualTo("LOGOUT");

        sessions.insert(userId, "r2".getBytes(), NOW, NOW.plus(LIFETIME));
        long id = jdbc.sql("select id from auth_refresh_token where token_hash = :h").param("h", "r2".getBytes())
                .query(Long.class).single();
        sessions.revoke(id, NOW);
        assertThat(reason(userId, "r2")).isEqualTo("REUSE");

        assertThat(sessions.revokeOthers(userId, NOW.plusSeconds(5))).isZero();
        assertThat(reason(userId, "r1")).isEqualTo("LOGOUT");
        assertThat(reason(userId, "r2")).isEqualTo("REUSE");
    }

    @Test
    void findForUpdateReturnsTheReasonOfARevokedRow() {
        long userId = user();
        sessions.insert(userId, "old".getBytes(), NOW, NOW.plus(LIFETIME));
        sessions.revokeOthers(userId, NOW);

        var row = sessions.findForUpdate("old".getBytes()).orElseThrow();
        // findForUpdate needs a transaction for the row lock to be meaningful; the read itself works without one
        assertThat(row.revokedReason()).isEqualTo("NEW_LOGIN");
        assertThat(row.replacedAt(NOW.plusSeconds(1))).isTrue();
        assertThat(row.replacedAt(NOW.plus(LIFETIME))).isFalse();
    }

    @Test
    void twoSimultaneousLoginsOfOneUserLeaveExactlyOneActiveSession() throws Exception {
        TokenService tokens = new TokenService(new NimbusJwtEncoder(new ImmutableSecret<>(
                new SecretKeySpec(Base64.getDecoder().decode(SECRET), "HmacSHA256"))),
                new JwtProperties(SECRET, "cricket-auction", Duration.ofMinutes(15), Duration.ZERO),
                new RefreshProperties(LIFETIME, Duration.ofSeconds(60)), sessions);
        TransactionTemplate tx = new TransactionTemplate(txManager);
        for (int i = 0; i < 10; i++) {
            long userId = user();
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Future<TokenService.Tokens>> logins = List.of(
                        pool.submit(() -> {
                            start.await();
                            return tx.execute(s -> tokens.openSession(userId, NOW));
                        }),
                        pool.submit(() -> {
                            start.await();
                            return tx.execute(s -> tokens.openSession(userId, NOW));
                        }));
                start.countDown();
                for (Future<TokenService.Tokens> login : logins) {
                    assertThat(login.get(15, TimeUnit.SECONDS).refreshToken()).as("iteration " + i).isNotBlank();
                }
            } finally {
                pool.shutdownNow();
            }
            assertThat(active(userId)).as("iteration " + i).isEqualTo(1);
            assertThat(jdbc.sql("select count(*) from auth_refresh_token where user_id = :u "
                    + "and revoked_reason = 'NEW_LOGIN'").param("u", userId).query(Long.class).single())
                    .as("iteration " + i).isEqualTo(1);
        }
    }
}
