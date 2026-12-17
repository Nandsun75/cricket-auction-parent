package com.cricketauction.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LogMaskerTest {

    @Test
    void masksPasswordsTokensAndPhoneFieldsInJson() {
        String masked = LogMasker.mask(
                "{\"username\":\"sam\",\"password\":\"s3cret!\",\"token\":\"abc.def\",\"phoneNumber\":\"+91 98765 43210\"}");
        assertThat(masked)
                .contains("\"username\":\"sam\"")
                .contains("\"password\":\"****\"")
                .contains("\"token\":\"****\"")
                .contains("\"phoneNumber\":\"****\"")
                .doesNotContain("s3cret").doesNotContain("abc.def").doesNotContain("98765");
    }

    @Test
    void masksPhoneNumbersInFreeTextAndBearerTokens() {
        assertThat(LogMasker.mask("call 9876543210 now")).isEqualTo("call **** now");
        assertThat(LogMasker.mask("Bearer eyJhbGciOi.payload.sig")).isEqualTo("Bearer ****");
        assertThat(LogMasker.mask("A valid bearer token is required.")).isEqualTo("A valid bearer token is required.");
    }

    @Test
    void keepsShortNumbersAndAmounts() {
        assertThat(LogMasker.mask("{\"basePrice\":2500,\"teamBudget\":1000000}"))
                .isEqualTo("{\"basePrice\":2500,\"teamBudget\":1000000}");
    }

    @Test
    void masksSensitiveQueryParameters() {
        assertThat(LogMasker.mask("a=1&token=xyz&b=2")).isEqualTo("a=1&token=****&b=2");
    }

    @Test
    void truncatesLongText() {
        assertThat(LogMasker.truncate("x".repeat(20), 5)).startsWith("xxxxx...(truncated, 20 chars)");
    }

    @Test
    void keepsUuidsUnchangedEvenWhenTheyContainLongDigitRuns() {
        // DEF-5: the phone masker used to eat 10+ digit-dash runs inside UUIDs (challengeId, requestId)
        String line = "{\"requestId\":\"0628219f-4b49-467a-a89b-94c73666dc35\","
                + "\"challengeId\":\"12345678-1234-1234-1234-123456789abc\"}";
        assertThat(LogMasker.mask(line)).isEqualTo(line);
    }

    @Test
    void stillMasksAPhoneNumberNextToAUuid() {
        String masked = LogMasker.mask(
                "id 12345678-1234-1234-1234-123456789abc phone 9876543210 done");
        assertThat(masked).contains("12345678-1234-1234-1234-123456789abc")
                .contains("phone **** done")
                .doesNotContain("9876543210");
    }

    @Test
    void masksOwnerPhoneFieldIncludingShortAndNumericValues() {
        String shortVal = LogMasker.mask("{\"name\":\"Hawks\",\"ownerPhone\":\"987654321\"}");
        assertThat(shortVal)
                .contains("\"ownerPhone\":\"****\"")
                .doesNotContain("987654321");

        String numericVal = LogMasker.mask("{\"name\":\"Hawks\",\"ownerPhone\":9876543210}");
        assertThat(numericVal)
                .contains("\"ownerPhone\":\"****\"")
                .doesNotContain("9876543210");
    }
}
