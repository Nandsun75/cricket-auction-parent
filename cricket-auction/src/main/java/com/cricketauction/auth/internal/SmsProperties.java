package com.cricketauction.auth.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** SMS provider selection and Twilio Verify settings (ADR-0019, ADR-0020). Credentials come only from env vars. */
@ConfigurationProperties("app.sms")
public record SmsProperties(
        @DefaultValue("twilio-verify") String provider,
        @DefaultValue("true") boolean realSmsEnabled,
        @DefaultValue Fake fake,
        @DefaultValue Twilio twilio) {

    public static final String FAKE = "fake";
    public static final String TWILIO_VERIFY = "twilio-verify";

    public SmsProperties {
        provider = provider == null ? TWILIO_VERIFY : provider;
        fake = fake == null ? new Fake("") : fake;
        twilio = twilio == null ? Twilio.defaults() : twilio;
    }

    public record Fake(@DefaultValue("") String outboxFile) {
        public Fake {
            outboxFile = outboxFile == null ? "" : outboxFile;
        }
    }

    public record Twilio(
            @DefaultValue("") String accountSid,
            @DefaultValue("") String authToken,
            @DefaultValue("") String verifyServiceSid,
            @DefaultValue("https://verify.twilio.com") String baseUrl,
            @DefaultValue("5s") Duration callTimeout,
            @DefaultValue("1m") Duration healthCheckTimeout,
            @DefaultValue("120s") Duration healthRecheckInterval,
            @DefaultValue CircuitBreaker circuitBreaker) {

        public Twilio {
            accountSid = accountSid == null ? "" : accountSid;
            authToken = authToken == null ? "" : authToken;
            verifyServiceSid = verifyServiceSid == null ? "" : verifyServiceSid;
            baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://verify.twilio.com" : baseUrl.strip();
            callTimeout = callTimeout == null ? Duration.ofSeconds(5) : callTimeout;
            healthCheckTimeout = healthCheckTimeout == null ? Duration.ofMinutes(1) : healthCheckTimeout;
            healthRecheckInterval = healthRecheckInterval == null ? Duration.ofSeconds(120) : healthRecheckInterval;
            circuitBreaker = circuitBreaker == null ? CircuitBreaker.defaults() : circuitBreaker;
        }

        public static Twilio defaults() {
            return new Twilio("", "", "", "https://verify.twilio.com", Duration.ofSeconds(5),
                    Duration.ofMinutes(1), Duration.ofSeconds(120), CircuitBreaker.defaults());
        }

        public record CircuitBreaker(
                @DefaultValue("10") int slidingWindowSize,
                @DefaultValue("5") int minimumNumberOfCalls,
                @DefaultValue("50") float failureRateThreshold,
                @DefaultValue("120s") Duration openDuration,
                @DefaultValue("3") int permittedCallsInHalfOpenState) {

            public CircuitBreaker {
                if (slidingWindowSize <= 0) {
                    slidingWindowSize = 10;
                }
                if (minimumNumberOfCalls <= 0) {
                    minimumNumberOfCalls = 5;
                }
                if (failureRateThreshold <= 0) {
                    failureRateThreshold = 50f;
                }
                openDuration = openDuration == null ? Duration.ofSeconds(120) : openDuration;
                if (permittedCallsInHalfOpenState <= 0) {
                    permittedCallsInHalfOpenState = 3;
                }
            }

            public static CircuitBreaker defaults() {
                return new CircuitBreaker(10, 5, 50f, Duration.ofSeconds(120), 3);
            }
        }
    }
}
