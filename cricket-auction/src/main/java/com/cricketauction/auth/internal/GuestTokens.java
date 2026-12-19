package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.security.ActiveGuestCheck;
import com.cricketauction.common.security.TokenClaims;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

/**
 * Reads the optional guest access token that register, login and their verify accept (FEAT-030 BR-1). The public
 * auth endpoints are not authenticated by the security filter chain (FEAT-001 BR-23), so the token is decoded
 * here with the same decoder. A missing, malformed, expired or non-guest token, or one whose guest has already
 * registered or been merged, counts as no guest token (AC-4, AC-5). The token never reaches a log line.
 */
@Component
class GuestTokens implements ActiveGuestCheck {

    private static final String BEARER = "bearer ";

    private final JwtDecoder decoder;
    private final UserRepository users;

    GuestTokens(JwtDecoder decoder, UserRepository users) {
        this.decoder = decoder;
        this.users = users;
    }

    /** The guest user id of the {@code Authorization} header's bearer token, or {@code null}. */
    Long guestUserId(String authorization) {
        if (authorization == null || authorization.length() <= BEARER.length()
                || !authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return null;
        }
        String token = authorization.substring(BEARER.length()).trim();
        if (token.isEmpty()) {
            return null;
        }
        Jwt jwt;
        try {
            // the decoder's validators reject a guest token whose user is no longer a guest (isActiveGuest)
            jwt = decoder.decode(token);
        } catch (JwtException | IllegalArgumentException e) {
            FinalLog.event("auth", "guest-token.ignored");
            return null;
        }
        if (!TokenClaims.isGuest(jwt)) {
            return null;
        }
        try {
            long id = Long.parseLong(jwt.getSubject());
            FinalLog.event("auth", "guest-token.accepted");
            return id;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** ADR-0026, FEAT-030 AC-2: a guest token is valid only while its user is still a guest. */
    @Override
    public boolean isActiveGuest(long userId) {
        return users.isGuest(userId);
    }
}
