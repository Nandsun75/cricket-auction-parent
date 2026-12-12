package com.cricketauction.auth.internal.otp;

import com.cricketauction.auth.internal.SmsProperties;
import com.cricketauction.auth.internal.otp.TwilioVerifyOtpProvider.HealthCheckOutcome;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Startup and recovery health check for Twilio Verify (ADR-0020).
 * Runs in the background after {@link ApplicationReadyEvent} and re-runs only while the breaker is not CLOSED.
 */
@Component
class TwilioHealthCheck implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(TwilioHealthCheck.class);

    private final SmsProperties sms;
    private final TwilioCircuitBreaker breaker;
    private final TwilioVerifyOtpProvider twilioProvider;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final AtomicReference<Instant> lastCheckedAt = new AtomicReference<>();
    private final Object scheduleLock = new Object();
    private ScheduledFuture<?> pendingRecheck;
    private volatile boolean shuttingDown;

    TwilioHealthCheck(SmsProperties sms, TwilioCircuitBreaker breaker,
                      ObjectProvider<TwilioVerifyOtpProvider> twilioProvider, Clock clock) {
        this.sms = sms;
        this.breaker = breaker;
        this.twilioProvider = twilioProvider.getIfAvailable();
        this.clock = clock;
        this.scheduler = breaker.isEnabled()
                ? Executors.newSingleThreadScheduledExecutor(r -> Thread.ofVirtual().name("twilio-health-check").unstarted(r))
                : null;
        if (breaker.isEnabled()) {
            breaker.onStateTransition(toState -> {
                if (toState == CircuitBreaker.State.CLOSED) {
                    cancelRecheck();
                } else if (toState == CircuitBreaker.State.OPEN || toState == CircuitBreaker.State.HALF_OPEN) {
                    scheduleRecheckIfAbsent();
                }
            });
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void onApplicationReady() {
        if (!breaker.isEnabled() || twilioProvider == null || scheduler == null) {
            return;
        }
        scheduler.execute(this::runCheck);
    }

    Instant lastCheckedAt() {
        return lastCheckedAt.get();
    }

    void runCheck() {
        if (shuttingDown || twilioProvider == null) {
            return;
        }
        HealthCheckOutcome outcome = twilioProvider.checkServiceHealth();
        lastCheckedAt.set(clock.instant());
        logOutcome(outcome);
        if (outcome.healthy()) {
            cancelRecheck();
            breaker.transitionToClosedState();
        } else {
            breaker.transitionToOpenState();
            scheduleRecheckIfAbsent();
        }
    }

    private void runRecheck() {
        synchronized (scheduleLock) {
            pendingRecheck = null;
        }
        runCheck();
    }

    private void scheduleRecheckIfAbsent() {
        if (shuttingDown || scheduler == null) {
            return;
        }
        long delayMs = Math.max(1L, sms.twilio().healthRecheckInterval().toMillis());
        synchronized (scheduleLock) {
            if (!shuttingDown && (pendingRecheck == null || pendingRecheck.isDone())) {
                pendingRecheck = scheduler.schedule(this::runRecheck, delayMs, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void cancelRecheck() {
        synchronized (scheduleLock) {
            if (pendingRecheck != null) {
                pendingRecheck.cancel(false);
                pendingRecheck = null;
            }
        }
    }

    private static void logOutcome(HealthCheckOutcome outcome) {
        var builder = outcome.healthy() ? log.atInfo() : log.atWarn();
        builder.addKeyValue("event", "twilio.health-check")
                .addKeyValue("status", outcome.healthy() ? "UP" : "DEGRADED")
                .addKeyValue("httpStatus", outcome.httpStatus())
                .addKeyValue("durationMs", outcome.durationMs());
        if (outcome.error() != null) {
            builder.addKeyValue("error", outcome.error());
        }
        builder.log(outcome.healthy() ? "Twilio Verify health check passed" : "Twilio Verify health check failed");
    }

    @Override
    public void destroy() {
        shuttingDown = true;
        cancelRecheck();
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
