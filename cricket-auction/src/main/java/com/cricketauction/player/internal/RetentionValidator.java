package com.cricketauction.player.internal;

import com.cricketauction.common.validation.RoundAmount;
import com.cricketauction.common.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/**
 * Strict JSON type and value checks for retention bodies (FEAT-027 BR-3, ADR-0021 round amounts). The auction
 * dependent rule (price at least the auction's {@code minBid}) runs in {@link RetentionService} once the auction
 * is locked. Errors are 400 {@code VALIDATION_FAILED} with {@code fieldErrors}, as for every other body.
 */
final class RetentionValidator {

    static final long MAX_PRICE = 1_000_000_000L;

    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,17}");

    record ValidRetain(long playerId, long price) {
    }

    record ValidChange(long price) {
    }

    private RetentionValidator() {
    }

    static ValidRetain validateRetain(RetainPlayerRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        Long playerId = asPlayerId(request.playerId());
        if (playerId == null) {
            errors.add(error("playerId", "must be a positive integer or a string of digits"));
        }
        Long price = validatePrice(request.price(), errors);
        validateCaptaincy(request.captaincy(), errors);
        throwIfErrors(errors);
        return new ValidRetain(playerId, price);
    }

    static ValidChange validateChange(ChangeRetainedRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        Long price = validatePrice(request.price(), errors);
        validateCaptaincy(request.captaincy(), errors);
        throwIfErrors(errors);
        return new ValidChange(price);
    }

    /** BR-3: the price is at least the auction's minimum bid; checked once the auction is known. */
    static void validateAtLeastMinBid(long price, long minBid) {
        if (price < minBid) {
            throwIfErrors(List.of(error("price", "must be at least the auction's minimum bid of " + minBid)));
        }
    }

    private static Long validatePrice(Object raw, List<Map<String, String>> errors) {
        Long price = asJsonLong(raw);
        if (price == null || price < 1 || price > MAX_PRICE) {
            errors.add(error("price", "must be an integer between 1 and 1,000,000,000"));
            return null;
        }
        if (!RoundAmount.isRound(price)) {
            errors.add(error("price", RoundAmount.MESSAGE));
            return null;
        }
        return price;
    }

    /** Captain and vice-captain come with FEAT-028; until then only {@code null} (or no key) is accepted. */
    private static void validateCaptaincy(Object raw, List<Map<String, String>> errors) {
        if (raw != null) {
            errors.add(error("captaincy", "must be null; captain and vice-captain cannot be set yet"));
        }
    }

    private static Long asPlayerId(Object raw) {
        if (raw instanceof String s) {
            return POSITIVE_ID.matcher(s).matches() ? Long.parseLong(s) : null;
        }
        Long value = asJsonLong(raw);
        return value != null && value > 0 ? value : null;
    }

    /** Accepts only JSON integer tokens fitting in a {@code long}; rejects decimals, strings and booleans. */
    private static Long asJsonLong(Object raw) {
        if (raw instanceof Integer i) {
            return i.longValue();
        }
        if (raw instanceof Long l) {
            return l;
        }
        return null;
    }

    private static void throwIfErrors(List<Map<String, String>> errors) {
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                    .withProperty("fieldErrors", List.copyOf(errors));
        }
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }
}
