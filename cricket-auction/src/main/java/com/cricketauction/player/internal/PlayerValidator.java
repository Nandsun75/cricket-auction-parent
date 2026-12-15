package com.cricketauction.player.internal;

import com.cricketauction.common.validation.ImageUpload;
import com.cricketauction.common.validation.RoundAmount;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

/**
 * Validates create, edit, list and photo inputs for {@code /api/v1/auctions/{id}/players}
 * (FEAT-004 BR-4, BR-5, BR-6, BR-9, BR-10).
 */
final class PlayerValidator {

    static final int MAX_NAME_LENGTH = 30;
    static final long MAX_PHOTO_BYTES = ImageUpload.MAX_BYTES;
    static final int DEFAULT_PAGE = 0;
    static final int DEFAULT_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;
    /** FEAT-004 BR-4 and FEAT-005 BR-6 "not a name" (user, 2026-12-15): one message, never echoing the value. */
    static final String NOT_A_NAME = "must be a name, not TRUE, FALSE, a number or an error value";
    /** FEAT-004 BR-4 and FEAT-005 BR-6 (user, 2026-12-15): a name may not start with a digit. */
    static final String STARTS_WITH_NUMBER = "must not start with a number";

    private static final Pattern PHONE_PATTERN = Pattern.compile("^[0-9]{1,10}$");
    /** Digits, optionally with spaces, dots, commas, + or - around them, and no letter (12345, 007, 1,000, 12.5). */
    private static final Pattern NUMBER_TEXT = Pattern.compile("^[0-9 .,+-]*[0-9][0-9 .,+-]*$");
    private static final Pattern POSITIVE_ID_PATTERN = Pattern.compile("^[1-9][0-9]*$");

    record ValidPlayer(String firstName, String lastName, PlayerRole role, String phone, Long basePrice) {
    }

    record ValidUpdate(ValidPlayer player, long version) {
    }

    record ListQuery(Set<PlayerStatus> statuses, Long soldTeamId) {
    }

    record PageQuery(int page, int size) {
    }

    record ValidatedPhoto(String contentType, String extension, byte[] bytes) {
    }

    private PlayerValidator() {
    }

    static ValidPlayer validateCreate(CreatePlayerRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ValidPlayer valid = validateFields(
                request.firstName(), request.lastName(), request.role(),
                request.phone(), request.basePrice(), errors);
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return valid;
    }

    static ValidUpdate validateUpdate(UpdatePlayerRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ValidPlayer valid = validateFields(
                request.firstName(), request.lastName(), request.role(),
                request.phone(), request.basePrice(), errors);
        Long version = asJsonLong(request.version());
        if (version == null || version < 0) {
            errors.add(error("version", "must be an integer greater than or equal to 0"));
        }
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ValidUpdate(valid, version);
    }

    static void validateBasePriceRange(Long basePrice, long minBid, long budgetPerTeam) {
        if (basePrice == null) {
            return;
        }
        if (basePrice < minBid) {
            throw validationFailed(List.of(
                    error("basePrice", "must be at least the auction's min bid (" + formatNumber(minBid) + ")")));
        }
        if (basePrice > budgetPerTeam) {
            throw validationFailed(List.of(
                    error("basePrice", "must not exceed the team budget (" + formatNumber(budgetPerTeam) + ")")));
        }
    }

    static ListQuery validateListQuery(String[] rawStatuses, String rawSoldTeamId) {
        List<Map<String, String>> errors = new ArrayList<>();

        Set<PlayerStatus> statuses = EnumSet.noneOf(PlayerStatus.class);
        if (rawStatuses != null) {
            boolean failed = false;
            for (String raw : rawStatuses) {
                PlayerStatus parsed = parseStatus(raw);
                if (parsed == null) {
                    failed = true;
                } else {
                    statuses.add(parsed);
                }
            }
            if (failed) {
                errors.add(error("status", "must be one of AVAILABLE, IN_BIDDING, SOLD, UNSOLD"));
            }
        }

        Long soldTeamId = null;
        if (rawSoldTeamId != null) {
            soldTeamId = parsePositiveId(rawSoldTeamId);
            if (soldTeamId == null) {
                errors.add(error("soldTeamId", "must be a positive integer"));
            }
        }

        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ListQuery(statuses, soldTeamId);
    }

    static PageQuery validateResultsPage(String rawPage, String rawSize) {
        List<Map<String, String>> errors = new ArrayList<>();

        int page = DEFAULT_PAGE;
        if (rawPage != null) {
            Integer parsed = parseNonNegativeInt(rawPage);
            if (parsed == null) {
                errors.add(error("page", "must be an integer greater than or equal to 0"));
            } else {
                page = parsed;
            }
        }

        int size = DEFAULT_SIZE;
        if (rawSize != null) {
            Integer parsed = parseNonNegativeInt(rawSize);
            if (parsed == null || parsed < 1 || parsed > MAX_PAGE_SIZE) {
                errors.add(error("size", "must be an integer between 1 and " + MAX_PAGE_SIZE));
            } else {
                size = parsed;
            }
        }

        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new PageQuery(page, size);
    }

    static Long parsePositiveId(String raw) {
        if (raw == null || !POSITIVE_ID_PATTERN.matcher(raw).matches()) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static ValidatedPhoto validatePhoto(MultipartFile file) {
        ImageUpload.ValidatedImage image = ImageUpload.validate(
                file,
                "PHOTO_TOO_LARGE",
                "Photo must be at most 5 MB.",
                "PHOTO_INVALID_TYPE",
                "Photo must be a JPEG or PNG image.");
        return new ValidatedPhoto(image.contentType(), image.extension(), image.bytes());
    }

    private static ValidPlayer validateFields(
            Object rawFirstName,
            Object rawLastName,
            Object rawRole,
            Object rawPhone,
            Object rawBasePrice,
            List<Map<String, String>> errors) {

        String firstName = rawFirstName instanceof String s ? s.strip() : null;
        if (firstName == null || firstName.isEmpty()
                || firstName.codePointCount(0, firstName.length()) > MAX_NAME_LENGTH) {
            errors.add(error("firstName", "must be a non-blank string of 1 to 30 characters"));
        } else if (nameProblem(firstName) != null) {
            errors.add(error("firstName", nameProblem(firstName)));
        }

        String lastName = null;
        if (rawLastName != null) {
            if (!(rawLastName instanceof String s)) {
                errors.add(error("lastName", "must be a string of at most 30 characters"));
            } else {
                String stripped = s.strip();
                if (!stripped.isEmpty()) {
                    if (stripped.codePointCount(0, stripped.length()) > MAX_NAME_LENGTH) {
                        errors.add(error("lastName", "must be at most 30 characters"));
                    } else if (nameProblem(stripped) != null) {
                        errors.add(error("lastName", nameProblem(stripped)));
                    } else {
                        lastName = stripped;
                    }
                }
            }
        }

        PlayerRole role = parseRole(rawRole);
        if (role == null) {
            errors.add(error("role", "must be one of BATSMAN, BOWLER, ALL_ROUNDER, WICKET_KEEPER"));
        }

        String phone = null;
        if (rawPhone != null) {
            if (!(rawPhone instanceof String s)) {
                errors.add(error("phone", "must be 1 to 10 digits"));
            } else if (!s.isEmpty()) {
                if (!PHONE_PATTERN.matcher(s).matches()) {
                    errors.add(error("phone", "must be 1 to 10 digits"));
                } else {
                    phone = s;
                }
            }
        }

        Long basePrice = null;
        if (rawBasePrice != null) {
            basePrice = asJsonLong(rawBasePrice);
            if (basePrice == null || basePrice < 1) {
                errors.add(error("basePrice", "must be a positive integer"));
            } else if (!RoundAmount.isRound(basePrice)) {
                errors.add(error("basePrice", RoundAmount.MESSAGE));
            }
        }

        if (!errors.isEmpty()) {
            return null;
        }
        return new ValidPlayer(firstName, lastName, role, phone, basePrice);
    }

    /**
     * A trimmed name that is the word TRUE or FALSE in any case, or only digits with spaces, dots, commas,
     * + or - (FEAT-004 BR-4, FEAT-005 BR-6). A name with a letter (Rohit2, Trueman) is a name.
     */
    static boolean isNotAName(String trimmed) {
        return "TRUE".equalsIgnoreCase(trimmed)
                || "FALSE".equalsIgnoreCase(trimmed)
                || NUMBER_TEXT.matcher(trimmed).matches();
    }

    /**
     * The message for a trimmed, non-blank name that breaks a name rule, or null: "not a name" first, then a
     * name starting with a digit 0-9 (2Pac). A digit later in the name (Rohit2) is fine.
     */
    static String nameProblem(String trimmed) {
        if (isNotAName(trimmed)) {
            return NOT_A_NAME;
        }
        char first = trimmed.charAt(0);
        return first >= '0' && first <= '9' ? STARTS_WITH_NUMBER : null;
    }

    private static Integer parseNonNegativeInt(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static PlayerRole parseRole(Object raw) {
        if (!(raw instanceof String s)) {
            return null;
        }
        return switch (s) {
            case "BATSMAN" -> PlayerRole.BATSMAN;
            case "BOWLER" -> PlayerRole.BOWLER;
            case "ALL_ROUNDER" -> PlayerRole.ALL_ROUNDER;
            case "WICKET_KEEPER" -> PlayerRole.WICKET_KEEPER;
            default -> null;
        };
    }

    private static PlayerStatus parseStatus(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw) {
            case "AVAILABLE" -> PlayerStatus.AVAILABLE;
            case "IN_BIDDING" -> PlayerStatus.IN_BIDDING;
            case "SOLD" -> PlayerStatus.SOLD;
            case "UNSOLD" -> PlayerStatus.UNSOLD;
            default -> null;
        };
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

    private static String formatNumber(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private static ApiException validationFailed(List<Map<String, String>> errors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                .withProperty("fieldErrors", List.copyOf(errors));
    }
}
