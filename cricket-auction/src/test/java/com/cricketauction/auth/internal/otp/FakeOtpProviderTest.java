package com.cricketauction.auth.internal.otp;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.auth.internal.OtpProperties;
import com.cricketauction.auth.internal.SmsProperties;
import com.cricketauction.auth.internal.otp.OtpProvider.CheckResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FakeOtpProviderTest {

    private static final String PHONE = "+919876543210";

    @TempDir
    Path dir;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-12T10:00:00Z"));
    private Path outbox;
    private FakeOtpProvider provider;

    @BeforeEach
    void setUp() {
        outbox = dir.resolve("outbox.jsonl");
        provider = newProvider(outbox.toString());
    }

    private FakeOtpProvider newProvider(String outboxFile) {
        OtpProperties otp = new OtpProperties(Duration.ofSeconds(30), Duration.ofMinutes(5), 3,
                new OtpProperties.PerIp(20), new OtpProperties.PerNumber(5, 10, 10), 1000, List.of(), "");
        SmsProperties sms = new SmsProperties("fake", true, new SmsProperties.Fake(outboxFile),
                new SmsProperties.Twilio("", "", ""));
        return new FakeOtpProvider(clock, otp, sms);
    }

    @Test
    void writesOneJsonLineWithTheTenDigitPhoneAndASixDigitCode() throws IOException {
        provider.start(PHONE);
        List<String> lines = Files.readAllLines(outbox, StandardCharsets.UTF_8);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).matches(
                "\\{\"phone\":\"9876543210\",\"code\":\"[0-9]{6}\",\"issuedAt\":\"2026-12-12T10:00:00Z\"}");
    }

    @Test
    void writesNothingWhenNoOutboxIsConfigured() {
        FakeOtpProvider noOutbox = newProvider("");
        noOutbox.start(PHONE);
        assertThat(outbox).doesNotExist();
    }

    @Test
    void approvesTheLatestCodeOnceAndThenForgetsIt() throws IOException {
        provider.start(PHONE);
        String code = lastCode();
        assertThat(provider.check(PHONE, code)).isEqualTo(CheckResult.APPROVED);
        assertThat(provider.check(PHONE, code)).isEqualTo(CheckResult.EXPIRED);
    }

    @Test
    void aWrongCodeIsWrongAndTheRightOneStillWorks() throws IOException {
        provider.start(PHONE);
        String code = lastCode();
        String wrong = "000000".equals(code) ? "111111" : "000000";
        assertThat(provider.check(PHONE, wrong)).isEqualTo(CheckResult.WRONG);
        assertThat(provider.check(PHONE, code)).isEqualTo(CheckResult.APPROVED);
    }

    @Test
    void aNewCodeReplacesTheOldOne() throws IOException {
        provider.start(PHONE);
        String first = lastCode();
        do {
            provider.start(PHONE);
        } while (lastCode().equals(first));
        assertThat(provider.check(PHONE, first)).isEqualTo(CheckResult.WRONG);
        assertThat(provider.check(PHONE, lastCode())).isEqualTo(CheckResult.APPROVED);
    }

    @Test
    void aCodeOlderThanTheValidityIsExpired() throws IOException {
        provider.start(PHONE);
        String code = lastCode();
        clock.set(clock.instant().plus(Duration.ofMinutes(5)));
        assertThat(provider.check(PHONE, code)).isEqualTo(CheckResult.EXPIRED);
    }

    @Test
    void anUnknownNumberIsExpired() {
        assertThat(provider.check("+916000000000", "123456")).isEqualTo(CheckResult.EXPIRED);
    }

    private String lastCode() throws IOException {
        List<String> lines = Files.readAllLines(outbox, StandardCharsets.UTF_8);
        String line = lines.getLast();
        int start = line.indexOf("\"code\":\"") + 8;
        return line.substring(start, start + 6);
    }

    /** A clock the test can move. */
    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            this.now = instant;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
