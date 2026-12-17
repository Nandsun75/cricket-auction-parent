package com.cricketauction.auth.internal;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** OTP limits (ADR-0019, FEAT-001 BR-6/BR-7). All values are configuration under {@code app.security.otp}. */
@ConfigurationProperties("app.security.otp")
public record OtpProperties(
        @DefaultValue("30s") Duration resendWait,
        @DefaultValue("5m") Duration validity,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue PerIp perIp,
        @DefaultValue PerNumber perNumber,
        @DefaultValue("1000") int dailySmsCap,
        List<String> testNumbers,
        String testCode) {

    public OtpProperties {
        testNumbers = testNumbers == null ? List.of()
                : testNumbers.stream().filter(n -> n != null && !n.isBlank()).map(String::strip).toList();
        testCode = testCode == null ? "" : testCode.strip();
    }

    public record PerIp(@DefaultValue("20") int hourly) {
    }

    public record PerNumber(@DefaultValue("5") int hourly, @DefaultValue("10") int daily,
                            @DefaultValue("10") int dailyWrongTries) {
    }
}
