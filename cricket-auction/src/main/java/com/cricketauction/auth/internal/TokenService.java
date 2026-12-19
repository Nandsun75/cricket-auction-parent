package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.Roles;
import com.cricketauction.common.security.TokenClaims;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Issues the access token (HS256 JWT, ADR-0006) and the opaque refresh token (ADR-0016). */
@Service
class TokenService {

    record Tokens(String accessToken, long expiresIn, String refreshToken) {
    }

    private final JwtEncoder jwtEncoder;
    private final JwtProperties jwt;
    private final RefreshProperties refresh;
    private final SessionRepository sessions;
    private final SecureRandom random = new SecureRandom();

    TokenService(JwtEncoder jwtEncoder, JwtProperties jwt, RefreshProperties refresh, SessionRepository sessions) {
        this.jwtEncoder = jwtEncoder;
        this.jwt = jwt;
        this.refresh = refresh;
        this.sessions = sessions;
    }

    /** Opens a new device session for the (registered) user and returns its tokens. */
    Tokens openSession(long userId, Instant now) {
        return openSession(userId, false, now);
    }

    /** Opens a new device session; a guest's access token carries {@code guest = true} (ADR-0026). */
    Tokens openSession(long userId, boolean guest, Instant now) {
        String refreshToken = newRefreshToken();
        if (!guest) {
            // one session per user (FEAT-016): lock the user, drop its expired rows, replace its active session.
            // A guest is a brand-new user with no other session.
            sessions.lockUser(userId);
            sessions.deleteDeadSessions(userId, now);
            int replaced = sessions.revokeOthers(userId, now);
            if (replaced > 0) {
                FinalLog.event("auth", "session.replaced", "revoked=" + replaced);
            }
        }
        sessions.insert(userId, sha256(refreshToken), now, now.plus(refresh.inactivityLifetime()));
        return new Tokens(accessToken(userId, guest, now), accessTtlSeconds(), refreshToken);
    }

    /** A fresh opaque refresh token; only its hash is ever stored. */
    String newRefreshToken() {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    long accessTtlSeconds() {
        return jwt.ttl().toSeconds();
    }

    String accessToken(long userId, Instant now) {
        return accessToken(userId, false, now);
    }

    /** The {@code guest} claim is only present (and {@code true}) for a guest; registered tokens are unchanged. */
    String accessToken(long userId, boolean guest, Instant now) {
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder()
                .issuer(jwt.issuer())
                .subject(Long.toString(userId))
                .issuedAt(now)
                .expiresAt(now.plus(jwt.ttl()))
                .claim(TokenClaims.ROLES, List.of(Roles.AUCTIONEER.name()));
        if (guest) {
            builder.claim(TokenClaims.GUEST, true);
        }
        JwtClaimsSet claims = builder.build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    static byte[] sha256(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
