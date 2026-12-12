package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuthStartupCheckTest {

    private static SmsProperties sms(String provider, boolean real, String outbox, String sid, String token,
                                     String service, String baseUrl) {
        return new SmsProperties(provider, real, new SmsProperties.Fake(outbox),
                new SmsProperties.Twilio(sid, token, service, baseUrl, Duration.ofSeconds(5),
                        Duration.ofMinutes(1), Duration.ofSeconds(120),
                        SmsProperties.Twilio.CircuitBreaker.defaults()));
    }

    private static SmsProperties fake() {
        return sms("fake", true, "", "", "", "", "https://verify.twilio.com");
    }

    private static SmsProperties twilio() {
        return sms("twilio-verify", true, "", "AC1", "tok", "VA1", "https://verify.twilio.com");
    }

    private static OtpProperties otp(List<String> numbers, String code) {
        return new OtpProperties(null, null, 3, new OtpProperties.PerIp(20), new OtpProperties.PerNumber(5, 10, 10),
                1000, numbers, code);
    }

    private static final OtpProperties PLAIN = otp(List.of(), "");

    @Test
    void fakeProviderIsAllowedInLocalAndTest() {
        assertThatCode(() -> AuthStartupCheck.check(Set.of("local"), fake(), PLAIN)).doesNotThrowAnyException();
        assertThatCode(() -> AuthStartupCheck.check(Set.of("test"), fake(), PLAIN)).doesNotThrowAnyException();
    }

    @Test
    void fakeProviderIsRefusedInOtherProfiles() {
        for (String profile : List.of("dev", "uat", "prod")) {
            assertThatThrownBy(() -> AuthStartupCheck.check(Set.of(profile), fake(), PLAIN))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("fake");
        }
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("test", "prod"), fake(), PLAIN))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void testNumbersAndTestCodeAreAllowedOnlyInDev() {
        OtpProperties withNumbers = otp(List.of("9876543210"), "123456");
        assertThatCode(() -> AuthStartupCheck.check(Set.of("dev"), twilio(), withNumbers)).doesNotThrowAnyException();
        for (String profile : List.of("local", "test", "uat", "prod")) {
            assertThatThrownBy(() -> AuthStartupCheck.check(Set.of(profile), fake(), withNumbers))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("test-numbers");
        }
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("uat"), twilio(), otp(List.of(), "123456")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void testCodeMustBeSixDigitsWhenConfigured() {
        for (OtpProperties bad : List.of(
                otp(List.of("9876543210"), ""),
                otp(List.of("9876543210"), "1234"),
                otp(List.of("9876543210"), "12345a"),
                otp(List.of(), "1234567"))) {
            assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("dev"), twilio(), bad))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("test-code");
        }
    }

    @Test
    void realSmsMayBeSwitchedOffOnlyInDev() {
        SmsProperties off = sms("twilio-verify", false, "", "AC1", "tok", "VA1", "https://verify.twilio.com");
        assertThatCode(() -> AuthStartupCheck.check(Set.of("dev"), off, PLAIN)).doesNotThrowAnyException();
        for (String profile : List.of("uat", "prod")) {
            assertThatThrownBy(() -> AuthStartupCheck.check(Set.of(profile), off, PLAIN))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("real-sms-enabled");
        }
    }

    @Test
    void twilioNeedsAllThreeCredentials() {
        assertThatCode(() -> AuthStartupCheck.check(Set.of("prod"), twilio(), PLAIN)).doesNotThrowAnyException();

        SmsProperties missingSid = sms("twilio-verify", true, "", "", "dummy-tok-val", "dummy-va-val",
                "https://verify.twilio.com");
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("prod"), missingSid, PLAIN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TWILIO_ACCOUNT_SID")
                .hasMessageNotContaining("TWILIO_AUTH_TOKEN")
                .hasMessageNotContaining("TWILIO_VERIFY_SERVICE_SID")
                .hasMessageNotContaining("dummy-tok-val")
                .hasMessageNotContaining("dummy-va-val");

        SmsProperties missingToken = sms("twilio-verify", true, "", "dummy-ac-val", "", "dummy-va-val",
                "https://verify.twilio.com");
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("prod"), missingToken, PLAIN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TWILIO_AUTH_TOKEN")
                .hasMessageNotContaining("TWILIO_ACCOUNT_SID")
                .hasMessageNotContaining("TWILIO_VERIFY_SERVICE_SID")
                .hasMessageNotContaining("dummy-ac-val")
                .hasMessageNotContaining("dummy-va-val");

        SmsProperties missingService = sms("twilio-verify", true, "", "dummy-ac-val", "dummy-tok-val", " ",
                "https://verify.twilio.com");
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("prod"), missingService, PLAIN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TWILIO_VERIFY_SERVICE_SID")
                .hasMessageNotContaining("TWILIO_ACCOUNT_SID")
                .hasMessageNotContaining("TWILIO_AUTH_TOKEN")
                .hasMessageNotContaining("dummy-ac-val")
                .hasMessageNotContaining("dummy-tok-val");
    }

    @Test
    void nonHttpsBaseUrlIsRefusedInUatAndProd() {
        SmsProperties httpBase = sms("twilio-verify", true, "", "AC1", "tok", "VA1", "http://localhost:8080");
        assertThatCode(() -> AuthStartupCheck.check(Set.of("dev"), httpBase, PLAIN)).doesNotThrowAnyException();
        for (String profile : List.of("uat", "prod")) {
            assertThatThrownBy(() -> AuthStartupCheck.check(Set.of(profile), httpBase, PLAIN))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("https://");
        }
    }

    @Test
    void outboxFileIsRefusedOutsideLocalAndTest() {
        SmsProperties withOutbox = sms("twilio-verify", true, "/tmp/outbox.jsonl", "AC1", "tok", "VA1",
                "https://verify.twilio.com");
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("dev"), withOutbox, PLAIN))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("outbox");
        SmsProperties fakeWithOutbox = sms("fake", true, "/tmp/outbox.jsonl", "", "", "",
                "https://verify.twilio.com");
        assertThatCode(() -> AuthStartupCheck.check(Set.of("test"), fakeWithOutbox, PLAIN)).doesNotThrowAnyException();
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("prod"), fakeWithOutbox, PLAIN))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unknownProviderIsRefused() {
        assertThatThrownBy(() -> AuthStartupCheck.check(Set.of("local"),
                sms("mystery", true, "", "", "", "", "https://verify.twilio.com"), PLAIN))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("app.sms.provider");
    }
}
