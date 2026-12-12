package com.cricketauction.auth.internal.otp;

import com.cricketauction.auth.internal.SmsProperties;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.functions.CheckedSupplier;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.Consumer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Resilience4j circuit breaker around Twilio Verify {@code start} and {@code check} (ADR-0020).
 * Disabled when the fake provider or {@code real-sms-enabled=false} is active.
 */
@Component
public class TwilioCircuitBreaker {

    static final String BREAKER_NAME = "twilio-verify";

    private final boolean enabled;
    private final CircuitBreaker breaker;

    TwilioCircuitBreaker(SmsProperties sms, ObjectProvider<MeterRegistry> meterRegistry) {
        this.enabled = SmsProperties.TWILIO_VERIFY.equals(sms.provider()) && sms.realSmsEnabled();
        if (!this.enabled) {
            this.breaker = null;
            return;
        }
        SmsProperties.Twilio.CircuitBreaker cfg = sms.twilio().circuitBreaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(cfg.slidingWindowSize())
                .minimumNumberOfCalls(cfg.minimumNumberOfCalls())
                .failureRateThreshold(cfg.failureRateThreshold())
                .waitDurationInOpenState(cfg.openDuration())
                .permittedNumberOfCallsInHalfOpenState(cfg.permittedCallsInHalfOpenState())
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                .ignoreExceptions(NonOutageOtpProviderException.class)
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
        this.breaker = registry.circuitBreaker(BREAKER_NAME);
        meterRegistry.ifAvailable(mr -> TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(mr));
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Checks whether a Twilio call is permitted before counting limits or tries. Releases any half-open permit
     * acquired here so the actual Twilio call consumes it later without leaking permits on early exits.
     */
    public boolean isCallPermitted() {
        if (!enabled) {
            return true;
        }
        if (breaker.tryAcquirePermission()) {
            breaker.releasePermission();
            return true;
        }
        return false;
    }

    <T> T execute(CheckedSupplier<T> supplier) {
        if (!enabled) {
            try {
                return supplier.get();
            } catch (RuntimeException e) {
                throw e;
            } catch (Throwable t) {
                throw new OtpProviderException("Twilio call failed", t);
            }
        }
        try {
            return CircuitBreaker.decorateCheckedSupplier(breaker, supplier).get();
        } catch (CallNotPermittedException e) {
            throw new OtpProviderException("Twilio circuit breaker is open", e);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new OtpProviderException("Twilio call failed", t);
        }
    }

    CircuitBreaker.State state() {
        return breaker == null ? CircuitBreaker.State.CLOSED : breaker.getState();
    }

    void transitionToOpenState() {
        if (breaker != null) {
            breaker.transitionToOpenState();
        }
    }

    void transitionToClosedState() {
        if (breaker != null && breaker.getState() != CircuitBreaker.State.CLOSED) {
            breaker.transitionToClosedState();
        }
    }

    void onStateTransition(Consumer<CircuitBreaker.State> listener) {
        if (breaker != null) {
            breaker.getEventPublisher().onStateTransition(event -> listener.accept(event.getStateTransition().getToState()));
        }
    }
}
