package com.cricketauction.auth.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** SMS provider selection (ADR-0019). Credentials come only from environment variables. */
@ConfigurationProperties("app.sms")
public record SmsProperties(
        @DefaultValue("twilio-verify") String provider,
        @DefaultValue("true") boolean realSmsEnabled,
        @DefaultValue Fake fake,
        @DefaultValue Twilio twilio) {

    public static final String FAKE = "fake";
    public static final String TWILIO_VERIFY = "twilio-verify";

    public record Fake(@DefaultValue("") String outboxFile) {
    }

    public record Twilio(@DefaultValue("") String accountSid, @DefaultValue("") String authToken,
                         @DefaultValue("") String verifyServiceSid) {
    }
}
