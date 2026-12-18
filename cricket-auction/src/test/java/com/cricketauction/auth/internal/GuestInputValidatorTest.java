package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.cricketauction.common.web.ApiException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

/** FEAT-029: names of a guest follow the registration rules; failures are 422 VALIDATION_FAILED. */
class GuestInputValidatorTest {

    @Test
    void acceptsAFirstNameAloneAndStripsNames() {
        assertThat(InputValidator.guest(new GuestRequest(" Ravi ", null)))
                .isEqualTo(new InputValidator.ValidGuest("Ravi", null));
        assertThat(InputValidator.guest(new GuestRequest("Ravi", "  ")))
                .isEqualTo(new InputValidator.ValidGuest("Ravi", null));
        assertThat(InputValidator.guest(new GuestRequest("Ravi", "Kumar")))
                .isEqualTo(new InputValidator.ValidGuest("Ravi", "Kumar"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "Sai Kiran", "Ravi1", "K.Rahul"})
    void rejectsABadFirstName(String first) {
        assertThat(failingFields(new GuestRequest(first, null))).containsExactly("firstName");
    }

    @Test
    void rejectsWrongTypesAndListsEveryFailingField() {
        assertThat(failingFields(new GuestRequest(42, List.of("x")))).containsExactly("firstName", "lastName");
        assertThat(failingFields(new GuestRequest("Ravi", "x".repeat(101)))).containsExactly("lastName");
    }

    @Test
    void aMissingBodyIsAValidationFailure() {
        assertThat(failingFields(null)).containsExactly("firstName");
    }

    @SuppressWarnings("unchecked")
    private static List<String> failingFields(GuestRequest request) {
        Throwable thrown = catchThrowable(() -> InputValidator.guest(request));
        assertThat(thrown).isInstanceOf(ApiException.class);
        ApiException e = (ApiException) thrown;
        assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
        return ((List<Map<String, String>>) e.properties().get("fieldErrors")).stream()
                .map(m -> m.get("field")).toList();
    }
}
