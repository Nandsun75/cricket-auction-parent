package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.internal.SessionRepository.SessionRow;
import com.cricketauction.common.web.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** FEAT-012 BR-2 to BR-6: every refresh/logout branch of {@link SessionService}. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-12T12:00:00Z");
    private static final long USER = 7L;
    private static final Duration LIFETIME = Duration.ofDays(90);
    private static final Duration GRACE = Duration.ofSeconds(60);

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Mock SessionRepository sessions;
    @Mock TokenService tokens;

    private SessionService service;

    @BeforeEach
    void setUp() {
        when(tokens.newRefreshToken()).thenReturn("new-refresh");
        when(tokens.accessToken(USER, NOW)).thenReturn("access");
        when(tokens.accessTtlSeconds()).thenReturn(900L);
        when(sessions.rotate(anyLong(), any(), any(), any(), any(), any())).thenReturn(true);
        service = new SessionService(sessions, tokens, new RefreshProperties(LIFETIME, GRACE), tx(), clock(),
                new AuthMetrics(meters));
    }

    private static TransactionTemplate tx() {
        return new TransactionTemplate(new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        });
    }

    private static Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static byte[] sha256(String token) {
        return TokenService.sha256(token);
    }

    /** A live session whose current token is "current". */
    private static SessionRow row(byte[] currentHash, Instant rotatedAt, Instant graceUsedAt) {
        return new SessionRow(1L, USER, currentHash, rotatedAt, graceUsedAt, NOW.plusSeconds(3600), null);
    }

    private static void assertInvalid(Throwable thrown) {
        assertThat(thrown).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(e.errorCode()).isEqualTo("INVALID_REFRESH_TOKEN");
        });
    }

    @Test
    void rotatesTheCurrentTokenAndIssuesANewPair() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(row(current, null, null)));

        TokenService.Tokens issued = service.refresh("current");

        assertThat(issued.accessToken()).isEqualTo("access");
        assertThat(issued.expiresIn()).isEqualTo(900);
        assertThat(issued.refreshToken()).isEqualTo("new-refresh");
        verify(sessions).rotate(1L, sha256("new-refresh"), current, NOW, NOW.plus(LIFETIME), null);
        verify(sessions, never()).revoke(anyLong(), any());
    }

    @Test
    void anUnknownTokenIsRejectedWithoutTouchingAnything() {
        when(sessions.findForUpdate(sha256("nobody"))).thenReturn(java.util.Optional.empty());

        assertInvalid(catchThrowable(() ->service.refresh("nobody")));
        verify(sessions, never()).revoke(anyLong(), any());
    }

    @Test
    void anExpiredOrLoggedOutTokenIsRejectedWithoutEndingOtherSessions() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(
                new SessionRow(1L, USER, current, null, null, NOW.minusSeconds(1), null)));
        assertInvalid(catchThrowable(() ->service.refresh("current")));

        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(
                new SessionRow(1L, USER, current, null, null, NOW.plusSeconds(3600), NOW.minusSeconds(1))));
        assertInvalid(catchThrowable(() ->service.refresh("current")));

        verify(sessions, never()).revoke(anyLong(), any());
    }

    @Test
    void theJustReplacedTokenWorksOnceMoreWithinTheGrace() {
        byte[] previous = sha256("r1");
        byte[] current = sha256("r2");
        when(sessions.findForUpdate(previous))
                .thenReturn(java.util.Optional.of(row(current, NOW.minusSeconds(10), null)));

        TokenService.Tokens issued = service.refresh("r1");

        assertThat(issued.refreshToken()).isEqualTo("new-refresh");
        verify(sessions).rotate(1L, sha256("new-refresh"), previous, NOW, NOW.plus(LIFETIME), NOW);
        verify(sessions, never()).revoke(anyLong(), any());
    }

    @Test
    void aThirdUseOfTheSameReplacedTokenEndsTheSession() {
        byte[] previous = sha256("r1");
        byte[] current = sha256("r2");
        when(sessions.findForUpdate(previous))
                .thenReturn(java.util.Optional.of(row(current, NOW.minusSeconds(10), NOW.minusSeconds(5))));

        assertInvalid(catchThrowable(() ->service.refresh("r1")));
        verify(sessions).revoke(1L, NOW);
    }

    @Test
    void reuseAfterTheGracePeriodEndsTheSession() {
        byte[] previous = sha256("r1");
        byte[] current = sha256("r2");
        when(sessions.findForUpdate(previous))
                .thenReturn(java.util.Optional.of(row(current, NOW.minus(GRACE).minusSeconds(1), null)));

        assertInvalid(catchThrowable(() ->service.refresh("r1")));
        verify(sessions).revoke(1L, NOW);
    }

    @Test
    void aRotationLostToAConcurrentRevokeIsRejected() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(row(current, null, null)));
        when(sessions.rotate(anyLong(), any(), any(), any(), any(), any())).thenReturn(false);

        assertInvalid(catchThrowable(() ->service.refresh("current")));
    }

    @Test
    void logoutEndsOnlyTheSessionOfThisUser() {
        when(sessions.revokeActive(sha256("r1"), USER, NOW)).thenReturn(1);

        service.logout(USER, "r1");

        verify(sessions).revokeActive(sha256("r1"), USER, NOW);
    }

    @Test
    void logoutOfAnUnknownExpiredLoggedOutOrForeignTokenIsRejected() {
        when(sessions.revokeActive(sha256("foreign"), USER, NOW)).thenReturn(0);

        assertInvalid(catchThrowable(() ->service.logout(USER, "foreign")));
    }

    @Test
    void logoutNeverTouchesTheAccessTokenValidity() {
        when(sessions.revokeActive(sha256("r1"), USER, NOW)).thenReturn(1);
        service.logout(USER, "r1");
        verify(tokens, never()).accessToken(anyLong(), any());
    }

    @Test
    void graceUsesTheConfiguredWindow() {
        byte[] previous = sha256("r1");
        SessionService custom = new SessionService(sessions, tokens, new RefreshProperties(LIFETIME,
                Duration.ofSeconds(5)), tx(), clock(), new AuthMetrics(meters));
        when(sessions.findForUpdate(previous))
                .thenReturn(java.util.Optional.of(row(sha256("r2"), NOW.minusSeconds(6), null)));

        assertInvalid(catchThrowable(() ->custom.refresh("r1")));
        verify(sessions).revoke(eq(1L), eq(NOW));
    }

    // ------------------------------------------------ FEAT-016: one session per user (BR-3, BR-4, BR-8a)

    private static void assertReplaced(Throwable thrown) {
        assertThat(thrown).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(e.errorCode()).isEqualTo("SESSION_REPLACED");
            assertThat(e.getMessage()).isEqualTo("You were signed out because you signed in on another phone.");
        });
    }

    private static SessionRow revoked(byte[] currentHash, Instant rotatedAt, Instant expiresAt, String reason) {
        return new SessionRow(1L, USER, currentHash, rotatedAt, null, expiresAt, NOW.minusSeconds(30), false, reason);
    }

    @Test
    void aTokenOfASessionReplacedByANewLoginIsSessionReplaced() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(
                revoked(current, null, NOW.plusSeconds(3600), "NEW_LOGIN")));

        assertReplaced(catchThrowable(() -> service.refresh("current")));
        verify(sessions, never()).rotate(anyLong(), any(), any(), any(), any(), any());
        verify(sessions, never()).revoke(anyLong(), any());
    }

    @Test
    void theGraceDoesNotApplyToAReplacedSessionAndThePreviousTokenIsReplacedToo() {
        byte[] previous = sha256("r1");
        when(sessions.findForUpdate(previous)).thenReturn(java.util.Optional.of(
                revoked(sha256("r2"), NOW.minusSeconds(10), NOW.plusSeconds(3600), "NEW_LOGIN")));

        assertReplaced(catchThrowable(() -> service.refresh("r1")));
        verify(sessions, never()).rotate(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void anExpiredReplacedRowIsInvalidNotReplaced() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(
                revoked(current, null, NOW, "NEW_LOGIN")));

        assertInvalid(catchThrowable(() -> service.refresh("current")));
    }

    @Test
    void sessionsEndedByLogoutOrReuseOrBeforeTheMigrationStayInvalidRefreshToken() {
        byte[] current = sha256("current");
        for (String reason : new String[] {"LOGOUT", "REUSE", null}) {
            when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(
                    revoked(current, null, NOW.plusSeconds(3600), reason)));
            assertInvalid(catchThrowable(() -> service.refresh("current")));
        }
    }

    @Test
    void aReplacedRefreshIsCountedAsReplaced() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(
                revoked(current, null, NOW.plusSeconds(3600), "NEW_LOGIN")));

        catchThrowable(() -> service.refresh("current"));

        assertThat(counted(AuthMetrics.REFRESHES, "outcome", "replaced")).isEqualTo(1);
        assertThat(counted(AuthMetrics.REFRESHES, "outcome", "invalid")).isEqualTo(0);
    }

    // ------------------------------------------------------------ metrics (Grafana)

    private double counted(String name, String... tags) {
        var counter = meters.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void refreshesAreCountedByOutcome() {
        byte[] current = sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(java.util.Optional.of(row(current, null, null)));
        service.refresh("current");

        byte[] previous = sha256("r1");
        when(sessions.findForUpdate(previous))
                .thenReturn(java.util.Optional.of(row(sha256("r2"), NOW.minusSeconds(10), null)));
        service.refresh("r1");

        when(sessions.findForUpdate(sha256("old")))
                .thenReturn(java.util.Optional.of(row(sha256("r3"), NOW.minusSeconds(10), NOW.minusSeconds(5))));
        catchThrowable(() -> service.refresh("old"));

        when(sessions.findForUpdate(sha256("nobody"))).thenReturn(java.util.Optional.empty());
        catchThrowable(() -> service.refresh("nobody"));

        assertThat(counted(AuthMetrics.REFRESHES, "outcome", "rotated")).isEqualTo(1);
        assertThat(counted(AuthMetrics.REFRESHES, "outcome", "grace")).isEqualTo(1);
        assertThat(counted(AuthMetrics.REFRESHES, "outcome", "reuse")).isEqualTo(1);
        assertThat(counted(AuthMetrics.REFRESHES, "outcome", "invalid")).isEqualTo(1);
    }

    @Test
    void onlyASuccessfulLogoutIsCounted() {
        when(sessions.revokeActive(sha256("r1"), USER, NOW)).thenReturn(1);
        when(sessions.revokeActive(sha256("foreign"), USER, NOW)).thenReturn(0);

        service.logout(USER, "r1");
        catchThrowable(() -> service.logout(USER, "foreign"));

        assertThat(counted(AuthMetrics.LOGOUTS)).isEqualTo(1);
    }
}
