package com.cricketauction.common.security;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Names of the access-token claims that modules read (ADR-0006, ADR-0026). The {@code auth} module issues them;
 * other modules read them through these helpers so no module depends on {@code auth} internals.
 */
public final class TokenClaims {

    /** Roles of the caller, e.g. {@code ["AUCTIONEER"]}. */
    public static final String ROLES = "roles";

    /** {@code true} only for a guest auctioneer without a phone number (ADR-0026); absent for registered users. */
    public static final String GUEST = "guest";

    private TokenClaims() {
    }

    /** Whether the token belongs to a guest session. A missing claim means a registered user. */
    public static boolean isGuest(Jwt jwt) {
        return jwt != null && Boolean.TRUE.equals(jwt.getClaimAsBoolean(GUEST));
    }
}
