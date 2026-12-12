package com.cricketauction.auth.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when the OTP configuration could weaken auth outside the profiles that may use it
 * (ADR-0019, FEAT-001 BR-14).
 */
@Component
class AuthStartupCheck implements InitializingBean {

    private static final Set<String> LOCAL_AND_TEST = Set.of("local", "test");
    private static final Set<String> DEV_ONLY = Set.of("dev");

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

        if (!SmsProperties.FAKE.equals(sms.provider()) && !SmsProperties.TWILIO_VERIFY.equals(sms.provider())) {
            problems.add("app.sms.provider must be 'fake' or 'twilio-verify'");
        }
        if (SmsProperties.FAKE.equals(sms.provider()) && !localOrTest) {
            problems.add("app.sms.provider=fake is allowed only in the local and test profiles");
        }
        if ((!otp.testNumbers().isEmpty() || !otp.testCode().isBlank()) && !devOnly) {
            problems.add("app.security.otp.test-numbers and test-code are allowed only in the dev profile");
        }
        if (!sms.realSmsEnabled() && !devOnly) {
            problems.add("app.sms.real-sms-enabled=false is allowed only in the dev profile");
        }
        if (SmsProperties.TWILIO_VERIFY.equals(sms.provider()) && twilioCredentialMissing(sms.twilio())) {
            problems.add("app.sms.provider=twilio-verify needs TWILIO_ACCOUNT_SID, TWILIO_AUTH_TOKEN "
                    + "and TWILIO_VERIFY_SERVICE_SID");
        }
        String outbox = sms.fake().outboxFile();
        if (outbox != null && !outbox.isBlank() && !localOrTest) {
            problems.add("app.sms.fake.outbox-file is allowed only in the local and test profiles");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Invalid auth configuration: " + String.join("; ", problems));
        }
    }

    private static boolean twilioCredentialMissing(SmsProperties.Twilio twilio) {
        return twilio.accountSid().isBlank() || twilio.authToken().isBlank() || twilio.verifyServiceSid().isBlank();
    }
}
