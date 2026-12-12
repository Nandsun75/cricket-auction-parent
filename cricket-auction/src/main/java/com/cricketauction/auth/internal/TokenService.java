package com.cricketauction.auth.internal;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.Roles;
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

    /** Opens a new device session for the user and returns its tokens. */
    Tokens openSession(long userId, Instant now) {
        String refreshToken = newRefreshToken();
        sessions.deleteDeadSessions(userId, now);
        sessions.insert(userId, sha256(refreshToken), now, now.plus(refresh.inactivityLifetime()));
        return new Tokens(accessToken(userId, now), accessTtlSeconds(), refreshToken);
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
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwt.issuer())
                .subject(Long.toString(userId))
                .issuedAt(now)
                .expiresAt(now.plus(jwt.ttl()))
                .claim("roles", List.of(Roles.AUCTIONEER.name()))
                .build();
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
