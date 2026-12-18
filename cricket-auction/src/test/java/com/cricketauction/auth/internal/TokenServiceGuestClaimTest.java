package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.TokenClaims;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** FEAT-029 BR-1, ADR-0026: only a guest's access token carries {@code guest = true}. */
class TokenServiceGuestClaimTest {

    private static final String SECRET = "dGVzdC1vbmx5LWp3dC1zZWNyZXQtMzItYnl0ZXMtbG9uZyEhIQ==";
    private static final Instant NOW = Instant.now();

    private final SecretKey key = new SecretKeySpec(Base64.getDecoder().decode(SECRET), "HmacSHA256");
    private final TokenService tokens = new TokenService(new NimbusJwtEncoder(new ImmutableSecret<>(key)),
            new JwtProperties(SECRET, "cricket-auction", Duration.ofMinutes(15), Duration.ZERO),
            new RefreshProperties(Duration.ofDays(90), Duration.ofSeconds(60)), Mockito.mock(SessionRepository.class));
    private final NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256)
            .build();

    @Test
    void aGuestTokenCarriesTheGuestClaimAndTheAuctioneerRole() {
        Jwt jwt = decoder.decode(tokens.accessToken(41L, true, NOW));

        assertThat(jwt.getSubject()).isEqualTo("41");
        assertThat(jwt.getClaimAsStringList(TokenClaims.ROLES)).containsExactly("AUCTIONEER");
        assertThat(jwt.getClaimAsBoolean(TokenClaims.GUEST)).isTrue();
        assertThat(TokenClaims.isGuest(jwt)).isTrue();
    }

    @Test
    void aRegisteredTokenIsUnchangedAndHasNoGuestClaim() {
        Jwt jwt = decoder.decode(tokens.accessToken(7L, NOW));

        assertThat(jwt.hasClaim(TokenClaims.GUEST)).isFalse();
        assertThat(TokenClaims.isGuest(jwt)).isFalse();
        assertThat(TokenClaims.isGuest(null)).isFalse();
    }

    @Test
    void openingAGuestSessionStoresTheSessionAndIssuesAGuestToken() {
        SessionRepository sessions = Mockito.mock(SessionRepository.class);
        TokenService service = new TokenService(new NimbusJwtEncoder(new ImmutableSecret<>(key)),
                new JwtProperties(SECRET, "cricket-auction", Duration.ofMinutes(15), Duration.ZERO),
                new RefreshProperties(Duration.ofDays(90), Duration.ofSeconds(60)), sessions);

        TokenService.Tokens issued = service.openSession(41L, true, NOW);

        assertThat(TokenClaims.isGuest(decoder.decode(issued.accessToken()))).isTrue();
        Mockito.verify(sessions).insert(Mockito.eq(41L), Mockito.any(), Mockito.eq(NOW),
                Mockito.eq(NOW.plus(Duration.ofDays(90))));
    }
}
