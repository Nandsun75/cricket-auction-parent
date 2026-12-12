package com.cricketauction.auth.internal.otp;

import com.cricketauction.auth.internal.OtpProperties;
import com.cricketauction.auth.internal.SmsProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * In-memory OTP provider for {@code local} and {@code test} (refused at startup elsewhere).
 * Behaves like Twilio Verify: only the latest code per number is kept; it is approved once within the validity
 * and then forgotten. When {@code app.sms.fake.outbox-file} is set, one JSON line per issued code is appended
 * so functional tests can read it (BR-18). No HTTP endpoint ever exposes a code.
 */
@Component
@ConditionalOnProperty(name = "app.sms.provider", havingValue = "fake")
public class FakeOtpProvider implements OtpProvider {

    private static final String COUNTRY_PREFIX = "+91";

    private record Issued(String code, Instant issuedAt) {
    }

    private final Map<String, Issued> latest = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final OtpProperties otp;
    private final Path outbox;
    private final Object outboxLock = new Object();

    FakeOtpProvider(Clock clock, OtpProperties otp, SmsProperties sms) {
        this.clock = clock;
        this.otp = otp;
        String file = sms.fake().outboxFile();
        this.outbox = file == null || file.isBlank() ? null : Path.of(file);
    }

    @Override
    public StartResult start(String phoneE164) {
        String code = "%06d".formatted(random.nextInt(1_000_000));
        Instant now = clock.instant();
        synchronized (outboxLock) {
            writeOutbox(phoneE164, code, now);
            latest.put(phoneE164, new Issued(code, now));
        }
        return new StartResult.Sent("fake-" + now.toEpochMilli());
    }

    @Override
    public CheckResult check(String phoneE164, String code) {
        Instant now = clock.instant();
        CheckResult[] result = new CheckResult[1];
        latest.compute(phoneE164, (phone, issued) -> {
            if (issued == null || !issued.issuedAt().plus(otp.validity()).isAfter(now)) {
                result[0] = CheckResult.EXPIRED;
                return null;
            }
            boolean right = MessageDigest.isEqual(
                    issued.code().getBytes(StandardCharsets.UTF_8), code.getBytes(StandardCharsets.UTF_8));
            result[0] = right ? CheckResult.APPROVED : CheckResult.WRONG;
            return right ? null : issued;
        });
        return result[0];
    }

    private void writeOutbox(String phoneE164, String code, Instant issuedAt) {
        if (outbox == null) {
            return;
        }
        String phone = phoneE164.startsWith(COUNTRY_PREFIX) ? phoneE164.substring(COUNTRY_PREFIX.length()) : phoneE164;
        String line = "{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\",\"issuedAt\":\"" + issuedAt + "\"}\n";
        try {
            Files.writeString(outbox, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
