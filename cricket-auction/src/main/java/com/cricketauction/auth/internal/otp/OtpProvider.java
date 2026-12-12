package com.cricketauction.auth.internal.otp;

/**
 * Outbound port to whatever generates, sends and checks the OTP (ADR-0019): Twilio Verify in dev/uat/prod
 * (FEAT-013), {@link FakeOtpProvider} in local/test. Phone numbers are E.164 ({@code +91} and 10 digits).
 */
public interface OtpProvider {

    /** Generates and sends a code to the number. Returns a reference id (the Verify SID) for traceability. */
    String start(String phoneE164);

    /** Checks the code against the number's pending verification. */
    CheckResult check(String phoneE164, String code);

    enum CheckResult { APPROVED, WRONG, EXPIRED, LOCKED }
}
