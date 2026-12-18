package com.cricketauction.auth.internal;

import com.cricketauction.auth.internal.InputValidator.ValidGuest;
import com.cricketauction.auth.internal.UserRepository.UserRow;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Guest auctioneers without a phone number (FEAT-029, ADR-0026): the guest session with its per-IP daily limit,
 * the daily limit of phone lookups by a guest, and {@code GET /me}. Neither a phone number nor a token reaches a
 * log line.
 */
@Service
class GuestService {

    static final Duration DAY = Duration.ofDays(1);

    private final UserRepository users;
    private final GuestLimitRepository limits;
    private final TokenService tokens;
    private final GuestProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final AuthMetrics metrics;

    GuestService(UserRepository users, GuestLimitRepository limits, TokenService tokens, GuestProperties props,
                 TransactionTemplate tx, Clock clock, AuthMetrics metrics) {
        this.users = users;
        this.limits = limits;
        this.tokens = tokens;
        this.props = props;
        this.tx = tx;
        this.clock = clock;
        this.metrics = metrics;
    }

    /** BR-1/BR-2: creates a guest user and opens its session, at most {@code maxPerIpPerDay} per client IP. */
    GuestSessionResponse start(ValidGuest guest, String clientIp) {
        Instant now = clock.instant();
        GuestSessionResponse response;
        try {
            response = tx.execute(status -> {
                limits.lock("guest-ip:" + clientIp);
                limits.deleteOlderThan(now.minus(DAY), 100);
                List<Instant> times = limits.findIpRequestTimes(clientIp, now.minus(DAY));
                int limit = props.maxPerIpPerDay();
                if (times.size() >= limit) {
                    FinalLog.event("auth", "guest.rate-limited");
                    throw limited("GUEST_RATE_LIMITED",
                            "Too many guest sessions from this network today. Please try again later.",
                            times.get(times.size() - limit).plus(DAY), now);
                }
                limits.insertRequest(clientIp, now);
                UserRow user = users.insertGuest(guest.firstName(), guest.lastName(), now);
                TokenService.Tokens issued = tokens.openSession(user.id(), true, now);
                FinalLog.event("auth", "guest.created");
                return new GuestSessionResponse(issued.accessToken(), "Bearer", issued.expiresIn(),
                        issued.refreshToken(), user.firstName(), user.lastName(), true);
            });
        } catch (ApiException e) {
            metrics.guestStarted(e.errorCode().toLowerCase(java.util.Locale.ROOT));
            throw e;
        }
        metrics.guestStarted("ok");
        return response;
    }

    /** BR-4: counts one phone lookup by a guest; the one past {@code lookupsPerDay} in 24 hours is refused. */
    @Transactional
    void countGuestLookup(long userId) {
        Instant now = clock.instant();
        limits.lock("guest-lookup:" + userId);
        List<Instant> times = limits.findLookupTimes(userId, now.minus(DAY));
        int limit = props.lookupsPerDay();
        if (times.size() >= limit) {
            FinalLog.event("auth", "guest.lookup-rate-limited");
            throw limited("LOOKUP_RATE_LIMITED", "Too many lookups today. Register to look up more users.",
                    times.get(times.size() - limit).plus(DAY), now);
        }
        limits.insertLookup(userId, now);
    }

    /** BR-5: the caller's own account; a guest has {@code guest = true} and no phone. */
    @Transactional(readOnly = true)
    MeResponse me(long userId) {
        return users.findProfile(userId)
                .map(p -> new MeResponse(p.id(), p.firstName(), p.lastName(), p.guest() ? null : p.phoneE164(),
                        p.guest()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
                        "A valid bearer token is required."));
    }

    private static ApiException limited(String errorCode, String message, Instant allowedAt, Instant now) {
        long seconds = Math.max(1, (Duration.between(now, allowedAt).toMillis() + 999) / 1000);
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, errorCode, message).withRetryAfter(seconds);
    }
}
