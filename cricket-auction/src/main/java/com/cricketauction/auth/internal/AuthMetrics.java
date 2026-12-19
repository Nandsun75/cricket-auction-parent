package com.cricketauction.auth.internal;

import com.cricketauction.common.metrics.BusinessMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Counters for sign-ups, logins, OTP codes and sessions (Grafana "CricketAuction app activity"). Tags hold only
 * fixed values: {@code purpose} is register or login, {@code outcome} is ok, an error code in lower case, or a
 * named result. Phone numbers, codes and tokens never become a tag.
 */
@Component
class AuthMetrics {

    static final String OTP_REQUESTS = BusinessMetrics.PREFIX + "auth.otp.requests";
    static final String OTP_VERIFICATIONS = BusinessMetrics.PREFIX + "auth.otp.verifications";
    static final String REGISTRATIONS = BusinessMetrics.PREFIX + "auth.registrations";
    static final String LOGINS = BusinessMetrics.PREFIX + "auth.logins";
    static final String REFRESHES = BusinessMetrics.PREFIX + "auth.token.refreshes";
    static final String LOGOUTS = BusinessMetrics.PREFIX + "auth.logouts";
    static final String GUEST_SESSIONS = BusinessMetrics.PREFIX + "auth.guest.sessions";

    private final MeterRegistry registry;
    private final Counter registrations;
    private final Counter logins;
    private final Counter logouts;

    AuthMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.registrations = Counter.builder(REGISTRATIONS)
                .description("New accounts created (registration OTP verified)").register(registry);
        this.logins = Counter.builder(LOGINS)
                .description("Successful logins (login OTP verified, or registration of an existing number)")
                .register(registry);
        this.logouts = Counter.builder(LOGOUTS).description("Sessions ended by logout").register(registry);
    }

    /** For unit tests that construct services by hand. */
    static AuthMetrics noop() {
        return new AuthMetrics(new SimpleMeterRegistry());
    }

    /**
     * An OTP request finished. {@code outcome}: {@code sent} (a real text went out), {@code test_code} (dev test
     * number, nothing sent) or the error code of the refusal.
     */
    void otpRequested(String purpose, String outcome) {
        Counter.builder(OTP_REQUESTS).description("OTP code requests by purpose and outcome")
                .tag("purpose", purpose.toLowerCase(Locale.ROOT)).tag("outcome", outcome)
                .register(registry).increment();
    }

    /** An OTP verification finished: {@code approved} or the error code of the refusal. */
    void otpVerified(String purpose, String outcome) {
        Counter.builder(OTP_VERIFICATIONS).description("OTP code checks by purpose and outcome")
                .tag("purpose", purpose.toLowerCase(Locale.ROOT)).tag("outcome", outcome)
                .register(registry).increment();
    }

    void registered() {
        registrations.increment();
    }

    void loggedIn() {
        logins.increment();
    }

    /** {@code outcome}: rotated, grace, reuse (session ended) or invalid. */
    void refreshed(String outcome) {
        Counter.builder(REFRESHES).description("Refresh-token calls by outcome")
                .tag("outcome", outcome).register(registry).increment();
    }

    void loggedOut() {
        logouts.increment();
    }

    /** A guest session request finished (FEAT-029): {@code ok} or the error code of the refusal in lower case. */
    void guestStarted(String outcome) {
        Counter.builder(GUEST_SESSIONS).description("Guest session requests by outcome")
                .tag("outcome", outcome).register(registry).increment();
    }
}
