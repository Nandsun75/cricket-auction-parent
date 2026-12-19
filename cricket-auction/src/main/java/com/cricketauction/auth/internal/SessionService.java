package com.cricketauction.auth.internal;

import com.cricketauction.auth.internal.SessionRepository.SessionRow;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Refresh-token rotation and logout (FEAT-012, ADR-0016). One row per device session: the presented token is
 * looked up as the current token or, within the reuse grace, as the one just replaced; reuse outside the
 * grace rules ends the session. Tokens never appear in a log line.
 */
@Service
class SessionService {

    private final SessionRepository sessions;
    private final TokenService tokens;
    private final RefreshProperties refresh;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final AuthMetrics metrics;

    SessionService(SessionRepository sessions, TokenService tokens, RefreshProperties refresh,
                   TransactionTemplate tx, Clock clock, AuthMetrics metrics) {
        this.sessions = sessions;
        this.tokens = tokens;
        this.refresh = refresh;
        this.tx = tx;
        this.clock = clock;
        this.metrics = metrics;
    }

    /** BR-2 to BR-5: replaces the refresh token (rotation) and issues a new access token. */
    TokenService.Tokens refresh(String refreshToken) {
        Instant now = clock.instant();
        byte[] hash = TokenService.sha256(refreshToken);
        Object outcome;
        try {
            outcome = tx.execute(status -> {
                SessionRow row = sessions.findForUpdate(hash).orElseThrow(SessionService::invalidRefresh);
                if (row.replacedAt(now)) {
                    // a newer login ended this session: no grace applies (FEAT-016 BR-3, BR-8a)
                    FinalLog.event("auth", "refresh.replaced");
                    throw replaced();
                }
                if (row.revokedAt() != null || !row.expiresAt().isAfter(now)) {
                    throw invalidRefresh();
                }
                boolean current = MessageDigest.isEqual(row.tokenHash(), hash);
                // the token was already replaced: the grace works once only (BR-3)
                boolean inGrace = !current && row.graceUsedAt() == null && row.rotatedAt() != null
                        && row.rotatedAt().isAfter(now.minus(refresh.reuseGrace()));
                if (current || inGrace) {
                    TokenService.Tokens issued = rotate(row, current ? row.tokenHash() : hash, now,
                            current ? null : now);
                    FinalLog.event("auth", current ? "refresh.rotated" : "refresh.grace");
                    return new Rotated(issued, current ? "rotated" : "grace");
                }
                return new Reuse(row.id());
            });
        } catch (ApiException e) {
            metrics.refreshed("SESSION_REPLACED".equals(e.errorCode()) ? "replaced" : "invalid");
            throw e;
        }
        if (outcome instanceof Reuse reuse) {
            // outside the read transaction: the revocation commits even though the answer is a 401
            sessions.revoke(reuse.sessionId(), now);
            FinalLog.event("auth", "refresh.reuse");
            metrics.refreshed("reuse");
            throw invalidRefresh();
        }
        Rotated rotated = (Rotated) outcome;
        metrics.refreshed(rotated.outcome());
        return rotated.tokens();
    }

    private record Reuse(long sessionId) {
    }

    private record Rotated(TokenService.Tokens tokens, String outcome) {
    }

    /** BR-6: ends only the session the token currently identifies; the access token stays valid until it expires. */
    void logout(long userId, String refreshToken) {
        Instant now = clock.instant();
        tx.executeWithoutResult(status -> {
            if (sessions.revokeActive(TokenService.sha256(refreshToken), userId, now) == 0) {
                throw invalidRefresh();
            }
            FinalLog.event("auth", "logout");
        });
        metrics.loggedOut();
    }

    /** {@code replacedHash} is the token this rotation retires: the old current one, or the grace-presented one. */
    private TokenService.Tokens rotate(SessionRow row, byte[] replacedHash, Instant now, Instant graceUsedAt) {
        String refreshToken = tokens.newRefreshToken();
        if (!sessions.rotate(row.id(), TokenService.sha256(refreshToken), replacedHash, now,
                now.plus(refresh.inactivityLifetime()), graceUsedAt)) {
            throw invalidRefresh();
        }
        String accessToken = row.guest() ? tokens.accessToken(row.userId(), true, now)
                : tokens.accessToken(row.userId(), now);
        return new TokenService.Tokens(accessToken, tokens.accessTtlSeconds(), refreshToken);
    }

    private static ApiException replaced() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_REPLACED",
                "You were signed out because you signed in on another phone.");
    }

    private static ApiException invalidRefresh() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN",
                "This refresh token is not valid. Please log in again.");
    }
}
