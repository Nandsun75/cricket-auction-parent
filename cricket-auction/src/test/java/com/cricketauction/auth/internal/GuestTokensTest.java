package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;

/** FEAT-030 BR-1, AC-4, AC-5: only a valid guest token names a guest; anything else counts as no token. */
@ExtendWith(MockitoExtension.class)
class GuestTokensTest {

    @Mock JwtDecoder decoder;
    @Mock UserRepository users;

    private GuestTokens tokens() {
        return new GuestTokens(decoder, users);
    }

    private static Jwt jwt(String subject, Boolean guest) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "HS256").subject(subject)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        if (guest != null) {
            builder.claim("guest", guest);
        }
        return builder.build();
    }

    @Test
    void aValidGuestTokenNamesTheGuest() {
        when(decoder.decode("abc")).thenReturn(jwt("7", true));

        assertThat(tokens().guestUserId("Bearer abc")).isEqualTo(7L);
        assertThat(tokens().guestUserId("bearer abc")).isEqualTo(7L);
    }

    @Test
    void noHeaderOrAnotherSchemeIsNoGuest() {
        assertThat(tokens().guestUserId(null)).isNull();
        assertThat(tokens().guestUserId("")).isNull();
        assertThat(tokens().guestUserId("Bearer ")).isNull();
        assertThat(tokens().guestUserId("Basic abc")).isNull();
        verify(decoder, never()).decode(anyString());
    }

    @Test
    void anInvalidExpiredOrEndedTokenIsNoGuest() {
        when(decoder.decode("bad")).thenThrow(new BadJwtException("malformed"));
        when(decoder.decode("old")).thenThrow(new JwtValidationException("expired", List.of(new OAuth2Error("invalid_token"))));

        assertThat(tokens().guestUserId("Bearer bad")).isNull();
        assertThat(tokens().guestUserId("Bearer old")).isNull();
    }

    @Test
    void aRegisteredUsersTokenIsNoGuest() {
        when(decoder.decode("reg")).thenReturn(jwt("9", null));
        when(decoder.decode("reg2")).thenReturn(jwt("9", false));

        assertThat(tokens().guestUserId("Bearer reg")).isNull();
        assertThat(tokens().guestUserId("Bearer reg2")).isNull();
    }

    @Test
    void aTokenIsActiveOnlyWhileItsUserIsStillAGuest() {
        when(users.isGuest(7L)).thenReturn(true);
        when(users.isGuest(8L)).thenReturn(false);

        assertThat(tokens().isActiveGuest(7L)).isTrue();
        assertThat(tokens().isActiveGuest(8L)).isFalse();
    }
}
