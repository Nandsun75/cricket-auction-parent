package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.internal.SessionRepository.SessionRow;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** FEAT-029 BR-5: a guest's refresh keeps the guest claim on the new access token. */
@ExtendWith(MockitoExtension.class)
class SessionServiceGuestTest {

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");

    @Mock SessionRepository sessions;
    @Mock TokenService tokens;

    @Test
    void refreshingAGuestSessionIssuesAGuestAccessToken() {
        byte[] current = TokenService.sha256("current");
        when(sessions.findForUpdate(current)).thenReturn(Optional.of(
                new SessionRow(1L, 41L, current, null, null, NOW.plusSeconds(3600), null, true)));
        when(sessions.rotate(anyLong(), any(), any(), any(), any(), any())).thenReturn(true);
        when(tokens.newRefreshToken()).thenReturn("new-refresh");
        when(tokens.accessToken(41L, true, NOW)).thenReturn("guest-access");
        when(tokens.accessTtlSeconds()).thenReturn(900L);
        SessionService service = new SessionService(sessions, tokens,
                new RefreshProperties(Duration.ofDays(90), Duration.ofSeconds(60)), tx(),
                Clock.fixed(NOW, ZoneOffset.UTC), new AuthMetrics(new SimpleMeterRegistry()));

        TokenService.Tokens issued = service.refresh("current");

        assertThat(issued.accessToken()).isEqualTo("guest-access");
        assertThat(issued.refreshToken()).isEqualTo("new-refresh");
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
}
