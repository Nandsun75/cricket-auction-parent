package com.cricketauction.auth.internal.otp;

import com.cricketauction.auth.internal.SmsProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Instant;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Health contributor {@code twilioVerify} (ADR-0020): follows the {@code twilio-verify} circuit breaker
 * ({@code UP} when CLOSED, {@code DEGRADED} when OPEN or HALF_OPEN). Never {@code DOWN}.
 * Named {@code twilioVerify} so it does not clash with the {@code twilio} health group.
 */
@Component("twilioVerifyHealthIndicator")
class TwilioHealthIndicator implements HealthIndicator {

    private final SmsProperties sms;
    private final TwilioCircuitBreaker breaker;
    private final TwilioHealthCheck healthCheck;

    TwilioHealthIndicator(SmsProperties sms, TwilioCircuitBreaker breaker, TwilioHealthCheck healthCheck) {
        this.sms = sms;
        this.breaker = breaker;
        this.healthCheck = healthCheck;
    }

    @Override
    public Health health() {
        if (SmsProperties.FAKE.equals(sms.provider())) {
            return Health.up().withDetail("mode", "fake").build();
        }
        if (!sms.realSmsEnabled()) {
            return Health.up().withDetail("mode", "disabled").build();
        }
        CircuitBreaker.State state = breaker.state();
        Health.Builder builder = state == CircuitBreaker.State.CLOSED ? Health.up() : Health.status("DEGRADED");
        builder.withDetail("breakerState", state.name());
        Instant checkedAt = healthCheck.lastCheckedAt();
        if (checkedAt != null) {
            builder.withDetail("lastCheckedAt", checkedAt.toString());
        }
        return builder.build();
    }
}
