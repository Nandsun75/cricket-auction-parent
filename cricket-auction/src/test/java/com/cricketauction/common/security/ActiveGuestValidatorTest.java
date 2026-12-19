package com.cricketauction.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.jwt.Jwt;

/** FEAT-030 AC-2, BR-5: a guest token stops working once its user is no longer a guest. */
class ActiveGuestValidatorTest {

    @SuppressWarnings("unchecked")
    private final ObjectProvider<ActiveGuestCheck> provider = mock(ObjectProvider.class);
    private final ActiveGuestCheck check = mock(ActiveGuestCheck.class);
    private final SecurityConfig.ActiveGuestValidator validator = new SecurityConfig.ActiveGuestValidator(provider);

    private static Jwt jwt(String subject, Boolean guest) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "HS256").subject(subject)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        if (guest != null) {
            builder.claim(TokenClaims.GUEST, guest);
        }
        return builder.build();
    }

    @Test
    void registeredTokensAreNotChecked() {
        when(provider.getIfAvailable()).thenReturn(check);

        assertThat(validator.validate(jwt("9", null)).hasErrors()).isFalse();
        verify(check, never()).isActiveGuest(anyLong());
    }

    @Test
    void aGuestTokenIsValidWhileTheUserIsAGuest() {
        when(provider.getIfAvailable()).thenReturn(check);
        when(check.isActiveGuest(7L)).thenReturn(true);

        assertThat(validator.validate(jwt("7", true)).hasErrors()).isFalse();
    }

    @Test
    void aGuestTokenOfARegisteredOrDeletedUserIsInvalid() {
        when(provider.getIfAvailable()).thenReturn(check);
        when(check.isActiveGuest(7L)).thenReturn(false);

        var result = validator.validate(jwt("7", true));
        assertThat(result.hasErrors()).isTrue();
        assertThat(result.getErrors()).anySatisfy(e -> assertThat(e.getErrorCode()).isEqualTo("invalid_token"));
        assertThat(validator.validate(jwt("not-a-number", true)).hasErrors()).isTrue();
    }

    @Test
    void withoutAnAuthModuleGuestTokensAreNotChecked() {
        when(provider.getIfAvailable()).thenReturn(null);

        assertThat(validator.validate(jwt("7", true)).hasErrors()).isFalse();
    }
}
