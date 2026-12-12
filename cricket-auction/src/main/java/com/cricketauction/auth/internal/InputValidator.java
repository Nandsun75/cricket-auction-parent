package com.cricketauction.auth.internal;

import com.cricketauction.common.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/**
 * Input rules of the OTP endpoints. All fields are validated together (FEAT-001 BR-16): a failing field other
 * than {@code phone} gives 400 VALIDATION_FAILED listing every failing field; a wrong phone alone gives
 * 400 INVALID_PHONE_NUMBER.
 */
final class InputValidator {

    private static final Pattern PHONE = Pattern.compile("^[6-9][0-9]{9}$");
    private static final Pattern NAME = Pattern.compile("^[\\p{L}\\p{M}]+$");
    private static final Pattern CODE = Pattern.compile("^[0-9]{6}$");
    private static final Pattern UUID_FORM = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final int MAX_NAME = 100;

    record ValidRegistration(String firstName, String lastName, String phone) {
        String phoneE164() {
            return "+91" + phone;
        }
    }

    record ValidVerification(UUID challengeId, String code) {
    }

    private InputValidator() {
    }

    static ValidRegistration registration(RegisterRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        String first = trimmed(request.firstName());
        if (first == null || !validName(first)) {
            errors.add(error("firstName", "must be one word of letters, 1 to 100 characters"));
        }
        String last = trimmed(request.lastName());
        boolean lastGiven = last != null && !last.isEmpty();
        if (lastGiven && !validName(last)) {
            errors.add(error("lastName", "must be one word of letters, up to 100 characters"));
        }
        String phone = request.phone();
        boolean phoneValid = phone != null && PHONE.matcher(phone).matches();
        if (!errors.isEmpty()) {
            if (!phoneValid) {
                errors.add(error("phone", "must be exactly 10 digits of an Indian mobile number"));
            }
            throw validationFailed(errors);
        }
        if (!phoneValid) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PHONE_NUMBER",
                    "The mobile number must be exactly 10 digits and start with 6, 7, 8 or 9.");
        }
        return new ValidRegistration(first, lastGiven ? last : null, phone);
    }

    static ValidVerification verification(VerifyRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        String id = request.challengeId();
        if (id == null || !UUID_FORM.matcher(id).matches()) {
            errors.add(error("challengeId", "must be a UUID"));
        }
        String code = request.code();
        if (code == null || !CODE.matcher(code).matches()) {
            errors.add(error("code", "must be exactly 6 digits"));
        }
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ValidVerification(UUID.fromString(id), code);
    }

    private static boolean validName(String name) {
        return !name.isEmpty() && name.length() <= MAX_NAME && NAME.matcher(name).matches();
    }

    private static String trimmed(String value) {
        return value == null ? null : value.strip();
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private static ApiException validationFailed(List<Map<String, String>> errors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                .withProperty("fieldErrors", List.copyOf(errors));
    }
}
