package com.cricketauction.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LogMaskerCodeTest {

    @Test
    void masksTheOtpCodeButNotTheErrorCode() {
        String masked = LogMasker.mask("{\"challengeId\":\"abc\",\"code\":\"482913\",\"errorCode\":\"INVALID_OTP\"}");
        assertThat(masked).doesNotContain("482913").contains("\"code\":\"****\"").contains("INVALID_OTP");
    }

    @Test
    void masksPhoneAndTokensInAVerifyAnswer() {
        String masked = LogMasker.mask(
                "{\"phone\":\"9876543210\",\"accessToken\":\"a.b.c\",\"refreshToken\":\"xyz\",\"firstName\":\"Ravi\"}");
        assertThat(masked).doesNotContain("9876543210").doesNotContain("a.b.c").doesNotContain("xyz")
                .contains("Ravi");
    }
}
