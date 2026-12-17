package com.cricketauction.team.internal;

import com.cricketauction.common.validation.ImageUpload;
import com.cricketauction.common.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

/**
 * Validates create, edit, logo and path inputs for {@code /api/v1/auctions/{id}/teams}
 * (FEAT-003 BR-3..BR-5, BR-8, BR-9; FEAT-014 BR-3, BR-4).
 */
final class TeamValidator {

    static final int MAX_NAME_LENGTH = 50;
    static final long MAX_LOGO_BYTES = ImageUpload.MAX_BYTES;
    private static final Pattern PHONE = Pattern.compile("^[6-9][0-9]{9}$");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("^[1-9][0-9]*$");

    record ValidTeam(String name, String ownerPhone) {
        String ownerPhoneE164() {
            return "+91" + ownerPhone;
        }
    }

    record ValidUpdate(ValidTeam team, long version) {
    }

    private TeamValidator() {
    }

    static ValidTeam validateCreate(TeamRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ValidTeam valid = validateTeamFields(request.name(), request.ownerPhone(), errors);
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return valid;
    }

    static ValidUpdate validateUpdate(UpdateTeamRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ValidTeam valid = validateTeamFields(request.name(), request.ownerPhone(), errors);
        Long version = asJsonLong(request.version());
        if (version == null || version < 0) {
            errors.add(error("version", "must be an integer greater than or equal to 0"));
        }
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ValidUpdate(valid, version);
    }

    static OptionalLong parsePositiveTeamId(String rawTeamId) {
        if (rawTeamId == null || !POSITIVE_INTEGER.matcher(rawTeamId).matches()) {
            return OptionalLong.empty();
        }
        try {
            long id = Long.parseLong(rawTeamId);
            return id > 0 ? OptionalLong.of(id) : OptionalLong.empty();
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    static ImageUpload.ValidatedImage validateLogo(MultipartFile file) {
        return ImageUpload.validate(
                file,
                "LOGO_TOO_LARGE",
                "Logo must be at most 5 MB.",
                "LOGO_INVALID_TYPE",
                "Logo must be a JPEG or PNG image.");
    }

    private static ValidTeam validateTeamFields(
            Object rawName,
            Object rawOwnerPhone,
            List<Map<String, String>> errors) {
        String name = rawName instanceof String s ? s.strip() : null;
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) {
            errors.add(error("name", "must be a non-blank string of 1 to 50 characters"));
        }

        String ownerPhone = rawOwnerPhone instanceof String p ? p : null;
        if (ownerPhone == null || !PHONE.matcher(ownerPhone).matches()) {
            errors.add(error("ownerPhone", "must be exactly 10 digits of an Indian mobile number"));
        }

        if (!errors.isEmpty()) {
            return null;
        }
        return new ValidTeam(name, ownerPhone);
    }

    private static Long asJsonLong(Object raw) {
        if (raw instanceof Integer i) {
            return i.longValue();
        }
        if (raw instanceof Long l) {
            return l;
        }
        return null;
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private static ApiException validationFailed(List<Map<String, String>> errors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                .withProperty("fieldErrors", List.copyOf(errors));
    }
}
