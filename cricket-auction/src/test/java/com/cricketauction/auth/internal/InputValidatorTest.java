package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class InputValidatorTest {

    private static final String PHONE = "9876543210";

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"+919876543210", "919876543210", "09876543210", "98765 43210", "98765-43210",
            "987654321", "98765432101", "5876543210", " 9876543210", "98765432a0"})
    void rejectsBadPhoneAlone(String phone) {
        assertThatThrownBy(() -> InputValidator.registration(new RegisterRequest("Ravi", "Kumar", phone)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.errorCode()).isEqualTo("INVALID_PHONE_NUMBER"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"6000000000", "7123456789", "8123456789", "9999999999"})
    void acceptsFirstDigitSixToNine(String phone) {
        assertThat(InputValidator.registration(new RegisterRequest("Ravi", null, phone)).phoneE164())
                .isEqualTo("+91" + phone);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "Sai Kiran", "K.Rahul", "D'Souza", "Ravi-K", "Ravi1"})
    void rejectsBadFirstName(String first) {
        assertThat(failingFields(new RegisterRequest(first, null, PHONE))).containsExactly("firstName");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Kumar Rao", "Kumar1"})
    void rejectsBadLastName(String last) {
        assertThat(failingFields(new RegisterRequest("Ravi", last, PHONE))).containsExactly("lastName");
    }

    @Test
    void rejectsNamesLongerThan100Characters() {
        String tooLong = "a".repeat(101);
        assertThat(failingFields(new RegisterRequest(tooLong, tooLong, PHONE)))
                .containsExactlyInAnyOrder("firstName", "lastName");
    }

    @Test
    void acceptsNamesOfExactly100Characters() {
        String name = "a".repeat(100);
        var valid = InputValidator.registration(new RegisterRequest(name, name, PHONE));
        assertThat(valid.firstName()).isEqualTo(name);
        assertThat(valid.lastName()).isEqualTo(name);
    }

    @Test
    void trimsNamesAndAcceptsDevanagariWithVowelSigns() {
        var valid = InputValidator.registration(new RegisterRequest("  \u0930\u0935\u093F  ", "   ", PHONE));
        assertThat(valid.firstName()).isEqualTo("\u0930\u0935\u093F");
        assertThat(valid.lastName()).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void missingEmptyOrBlankLastNameBecomesNull(String last) {
        assertThat(InputValidator.registration(new RegisterRequest("Ravi", last, PHONE)).lastName()).isNull();
    }

    @Test
    void invalidNameAndPhoneTogetherListBothAndAnswerValidationFailed() {
        assertThatThrownBy(() -> InputValidator.registration(new RegisterRequest("Sai Kiran", null, "+919876543210")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactlyInAnyOrder("firstName", "phone");
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"12345", "1234567", "12a456", " 12345", "\u0661\u0662\u0663\u0664\u0665\u0666"})
    void rejectsBadCode(String code) {
        var request = new VerifyRequest("5f1c1b9e-0a53-4a0e-9c53-2a8d3f1d9e11", code);
        assertThatThrownBy(() -> InputValidator.verification(request))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("code"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not-a-uuid", "1-1-1-1-1", "5f1c1b9e0a534a0e9c532a8d3f1d9e11"})
    void rejectsBadChallengeId(String id) {
        var request = new VerifyRequest(id, "123456");
        assertThatThrownBy(() -> InputValidator.verification(request))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("challengeId"));
    }

    @Test
    void emptyVerifyBodyListsBothFields() {
        assertThatThrownBy(() -> InputValidator.verification(new VerifyRequest(null, null)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(fields(e)).containsExactlyInAnyOrder("challengeId", "code"));
    }

    @Test
    void acceptsAWellFormedVerification() {
        var valid = InputValidator.verification(new VerifyRequest("5f1c1b9e-0a53-4a0e-9c53-2a8d3f1d9e11", "004213"));
        assertThat(valid.code()).isEqualTo("004213");
        assertThat(valid.challengeId()).hasToString("5f1c1b9e-0a53-4a0e-9c53-2a8d3f1d9e11");
    }

    private static List<String> failingFields(RegisterRequest request) {
        try {
            InputValidator.registration(request);
        } catch (ApiException e) {
            assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
            return fields(e);
        }
        throw new AssertionError("expected a validation error");
    }

    @SuppressWarnings("unchecked")
    private static List<String> fields(ApiException e) {
        return ((List<Map<String, String>>) e.properties().get("fieldErrors")).stream()
                .map(m -> m.get("field")).toList();
    }

    @Test
    void phoneAsAJsonNumberIsAnInvalidPhone() {
        assertThatThrownBy(() -> InputValidator.registration(new RegisterRequest("Ravi", "Kumar", 9876543210L)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.errorCode()).isEqualTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    void wrongTypedNamesAreFailingFieldsAndListThePhoneToo() {
        assertThatThrownBy(() -> InputValidator.registration(new RegisterRequest(List.of("Ravi"), null, 9876543210L)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactlyInAnyOrder("firstName", "phone");
                });
        assertThat(failingFields(new RegisterRequest("Ravi", Map.of("a", 1), PHONE))).containsExactly("lastName");
    }

    @Test
    void codeOrChallengeIdAsAJsonNumberIsRejected() {
        assertThatThrownBy(() -> InputValidator.verification(
                new VerifyRequest("5f1c1b9e-0a53-4a0e-9c53-2a8d3f1d9e11", 482913)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("code"));
        assertThatThrownBy(() -> InputValidator.verification(new VerifyRequest(12345, "123456")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("challengeId"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"+919876543210", "09876543210", "98765 43210", "987654321", "5876543210"})
    void loginRejectsBadPhone(String phone) {
        assertThatThrownBy(() -> InputValidator.login(new LoginRequest(phone)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.errorCode()).isEqualTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    void loginRejectsAPhoneThatIsNotAString() {
        assertThatThrownBy(() -> InputValidator.login(new LoginRequest(9876543210L)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.errorCode()).isEqualTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    void loginAcceptsATenDigitNumber() {
        assertThat(InputValidator.login(new LoginRequest(PHONE)).phoneE164()).isEqualTo("+91" + PHONE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void rejectsAMissingOrBlankRefreshToken(String token) {
        assertThatThrownBy(() -> InputValidator.refreshToken(new RefreshRequest(token)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactly("refreshToken");
                });
    }

    @Test
    void rejectsARefreshTokenThatIsNotAString() {
        assertThatThrownBy(() -> InputValidator.refreshToken(new RefreshRequest(12345)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactly("refreshToken");
                });
    }

    @Test
    void acceptsANonBlankRefreshToken() {
        assertThat(InputValidator.refreshToken(new RefreshRequest(" abc "))).isEqualTo(" abc ");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"+919876500001", "98765 00001", "987650000", "98765000011", "5876500001",
            "0876500001", "abcdefghij", " 9876500001", "9876500001\n"})
    void lookupRejectsBadPhoneWithValidationFailedFieldPhone(String phone) {
        assertThatThrownBy(() -> InputValidator.lookupPhoneE164(phone))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactly("phone");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"6000000000", "7123456789", "8123456789", "9876500001"})
    void lookupAcceptsTenDigitIndianMobileAndReturnsE164(String phone) {
        assertThat(InputValidator.lookupPhoneE164(phone)).isEqualTo("+91" + phone);
    }
}
