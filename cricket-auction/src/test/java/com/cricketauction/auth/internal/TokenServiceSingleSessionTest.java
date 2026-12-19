package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.common.security.JwtProperties;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** FEAT-016 BR-1: opening a session locks the user, drops expired rows and replaces the other active session. */
class TokenServiceSingleSessionTest {

    private static final String SECRET = "dGVzdC1vbmx5LWp3dC1zZWNyZXQtMzItYnl0ZXMtbG9uZyEhIQ==";
    private static final Instant NOW = Instant.parse("2026-12-19T06:00:00Z");

    private final SecretKey key = new SecretKeySpec(Base64.getDecoder().decode(SECRET), "HmacSHA256");
    private final SessionRepository sessions = Mockito.mock(SessionRepository.class);
    private final TokenService service = new TokenService(new NimbusJwtEncoder(new ImmutableSecret<>(key)),
            new JwtProperties(SECRET, "cricket-auction", Duration.ofMinutes(15), Duration.ZERO),
            new RefreshProperties(Duration.ofDays(90), Duration.ofSeconds(60)), sessions);

    @Test
    void aRegisteredLoginLocksTheUserThenReplacesTheOtherSessionThenInsertsTheNewOne() {
        Mockito.when(sessions.revokeOthers(7L, NOW)).thenReturn(1);

        TokenService.Tokens issued = service.openSession(7L, NOW);

        assertThat(issued.refreshToken()).isNotBlank();
        InOrder order = Mockito.inOrder(sessions);
        order.verify(sessions).lockUser(7L);
        order.verify(sessions).deleteDeadSessions(7L, NOW);
        order.verify(sessions).revokeOthers(7L, NOW);
        order.verify(sessions).insert(Mockito.eq(7L), Mockito.any(), Mockito.eq(NOW),
                Mockito.eq(NOW.plus(Duration.ofDays(90))));
    }

    @Test
    void aGuestSessionHasNothingToReplace() {
        service.openSession(41L, true, NOW);

        Mockito.verify(sessions, Mockito.never()).lockUser(Mockito.anyLong());
        Mockito.verify(sessions, Mockito.never()).revokeOthers(Mockito.anyLong(), Mockito.any());
    }
}
