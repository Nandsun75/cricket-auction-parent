package com.cricketauction.auth.internal;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when the OTP configuration could weaken auth outside the profiles that may use it
 * (ADR-0019, FEAT-001 BR-14, FEAT-013 BR-7).
 */
@Component
class AuthStartupCheck implements InitializingBean {

    private static final Set<String> LOCAL_AND_TEST = Set.of("local", "test");
    private static final Set<String> DEV_ONLY = Set.of("dev");
    private static final Set<String> HTTPS_REQUIRED_PROFILES = Set.of("uat", "prod");
    private static final Pattern SIX_DIGITS = Pattern.compile("^[0-9]{6}$");

    private final Environment environment;
    private final SmsProperties sms;
    private final OtpProperties otp;

    AuthStartupCheck(Environment environment, SmsProperties sms, OtpProperties otp) {
        this.environment = environment;
        this.sms = sms;
        this.otp = otp;
    }

    @Override
    public void afterPropertiesSet() {
        String[] active = environment.getActiveProfiles();
        Set<String> profiles = Set.of(active.length > 0 ? active : environment.getDefaultProfiles());
        check(profiles, sms, otp);
    }

    static void check(Set<String> profiles, SmsProperties sms, OtpProperties otp) {
        List<String> problems = new ArrayList<>();
        boolean localOrTest = LOCAL_AND_TEST.containsAll(profiles);
        boolean devOnly = DEV_ONLY.containsAll(profiles);
        boolean httpsRequired = profiles.stream().anyMatch(HTTPS_REQUIRED_PROFILES::contains);

        if (!SmsProperties.FAKE.equals(sms.provider()) && !SmsProperties.TWILIO_VERIFY.equals(sms.provider())) {
            problems.add("app.sms.provider must be 'fake' or 'twilio-verify'");
        }
        if (SmsProperties.FAKE.equals(sms.provider()) && !localOrTest) {
            problems.add("app.sms.provider=fake is allowed only in the local and test profiles");
        }
        if ((!otp.testNumbers().isEmpty() || !otp.testCode().isBlank()) && !devOnly) {
            problems.add("app.security.otp.test-numbers and test-code are allowed only in the dev profile");
        }
        if ((!otp.testNumbers().isEmpty() || !otp.testCode().isBlank())
                && !SIX_DIGITS.matcher(otp.testCode()).matches()) {
            problems.add("app.security.otp.test-code must be 6 digits");
        }
        if (!sms.realSmsEnabled() && !devOnly) {
            problems.add("app.sms.real-sms-enabled=false is allowed only in the dev profile");
        }
        if (SmsProperties.TWILIO_VERIFY.equals(sms.provider())) {
            List<String> missingCredentials = missingTwilioCredentials(sms.twilio());
            if (!missingCredentials.isEmpty()) {
                problems.add("app.sms.provider=twilio-verify needs " + String.join(", ", missingCredentials));
            }
        }
        if (httpsRequired && !isHttpsUrl(sms.twilio().baseUrl())) {
            problems.add("app.sms.twilio.base-url must start with https:// in uat and prod");
        }
        String outbox = sms.fake().outboxFile();
        if (outbox != null && !outbox.isBlank() && !localOrTest) {
            problems.add("app.sms.fake.outbox-file is allowed only in the local and test profiles");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Invalid auth configuration: " + String.join("; ", problems));
        }
    }

    private static List<String> missingTwilioCredentials(SmsProperties.Twilio twilio) {
        List<String> missing = new ArrayList<>();
        if (twilio.accountSid().isBlank()) {
            missing.add("TWILIO_ACCOUNT_SID");
        }
        if (twilio.authToken().isBlank()) {
            missing.add("TWILIO_AUTH_TOKEN");
        }
        if (twilio.verifyServiceSid().isBlank()) {
            missing.add("TWILIO_VERIFY_SERVICE_SID");
        }
        return missing;
    }

    private static boolean isHttpsUrl(String baseUrl) {
        if (baseUrl == null || !baseUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && !uri.getHost().isBlank();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
