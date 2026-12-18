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

    record ValidLogin(String phone) {
        String phoneE164() {
            return "+91" + phone;
        }
    }

    record ValidVerification(UUID challengeId, String code) {
    }

    record ValidGuest(String firstName, String lastName) {
    }

    private InputValidator() {
    }

    static ValidRegistration registration(RegisterRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        String first = request.firstName() instanceof String f ? f.strip() : null;
        if (first == null || !validName(first)) {
            errors.add(error("firstName", "must be one word of letters, 1 to 100 characters"));
        }
        Object rawLast = request.lastName();
        String last = rawLast instanceof String l ? l.strip() : null;
        boolean lastGiven = rawLast != null && (!(rawLast instanceof String) || !last.isEmpty());
        if (lastGiven && (last == null || !validName(last))) {
            errors.add(error("lastName", "must be one word of letters, up to 100 characters"));
        }
        String phone = request.phone() instanceof String p ? p : null;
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

    /**
     * FEAT-029: the same name rules as a registration; any failing field gives 422 VALIDATION_FAILED listing every
     * failing field (the story's API contract).
     */
    static ValidGuest guest(GuestRequest request) {
        if (request == null) {
            request = new GuestRequest(null, null);
        }
        List<Map<String, String>> errors = new ArrayList<>();
        String first = request.firstName() instanceof String f ? f.strip() : null;
        if (first == null || !validName(first)) {
            errors.add(error("firstName", "must be one word of letters, 1 to 100 characters"));
        }
        Object rawLast = request.lastName();
        String last = rawLast instanceof String l ? l.strip() : null;
        boolean lastGiven = rawLast != null && (!(rawLast instanceof String) || !last.isEmpty());
        if (lastGiven && (last == null || !validName(last))) {
            errors.add(error("lastName", "must be one word of letters, up to 100 characters"));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "VALIDATION_FAILED", "Request validation failed.")
                    .withProperty("fieldErrors", List.copyOf(errors));
        }
        return new ValidGuest(first, lastGiven ? last : null);
    }

    static ValidLogin login(LoginRequest request) {
        String phone = request.phone() instanceof String p ? p : null;
        if (phone == null || !PHONE.matcher(phone).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PHONE_NUMBER",
                    "The mobile number must be exactly 10 digits and start with 6, 7, 8 or 9.");
        }
        return new ValidLogin(phone);
    }

    static ValidVerification verification(VerifyRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        String id = request.challengeId() instanceof String i ? i : null;
        if (id == null || !UUID_FORM.matcher(id).matches()) {
            errors.add(error("challengeId", "must be a UUID"));
        }
        String code = request.code() instanceof String c ? c : null;
        if (code == null || !CODE.matcher(code).matches()) {
            errors.add(error("code", "must be exactly 6 digits"));
        }
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ValidVerification(UUID.fromString(id), code);
    }

    /** FEAT-012 BR-5/BR-6: the refresh token must be a non-blank string; anything else is a validation failure. */
    static String refreshToken(RefreshRequest request) {
        if (request.refreshToken() instanceof String t && !t.isBlank()) {
            return t;
        }
        throw validationFailed(List.of(error("refreshToken", "must be a non-blank string")));
    }

    /** FEAT-022 BR-2: lookup query param must be exactly 10 digits starting with 6-9; else VALIDATION_FAILED. */
    static String lookupPhoneE164(String phone) {
        if (phone == null || phone.length() != 10 || !PHONE.matcher(phone).matches()) {
            throw validationFailed(List.of(error("phone", "must be exactly 10 digits of an Indian mobile number")));
        }
        return "+91" + phone;
    }

    private static boolean validName(String name) {
        return !name.isEmpty() && name.length() <= MAX_NAME && NAME.matcher(name).matches();
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private static ApiException validationFailed(List<Map<String, String>> errors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                .withProperty("fieldErrors", List.copyOf(errors));
    }
}
