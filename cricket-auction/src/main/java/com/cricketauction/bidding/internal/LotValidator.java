package com.cricketauction.bidding.internal;

import com.cricketauction.common.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Strict JSON type and value validator for lot and bid action payloads (FEAT-007 BR-9, FEAT-023 BR-1/BR-6). */
final class LotValidator {

    record ValidUnsold(String lotId, long version) {
    }

    record ValidSold(String lotId, long version) {
    }

    record ValidBid(String lotId, long version, long amount) {
    }

    private record LotAndVersion(String lotId, Long version) {
    }

    /** Chosen id that matches no player (ids are positive); the service answers 404 after the auction checks. */
    static final long NO_SUCH_PLAYER = 0L;

    private static final Pattern PLAYER_ID = Pattern.compile("[1-9][0-9]{0,17}");

    private LotValidator() {
    }

    static ValidUnsold validateUnsold(UnsoldRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        LotAndVersion base = validateLotAndVersion(request.lotId(), request.version(), errors);
        throwIfErrors(errors);
        return new ValidUnsold(base.lotId(), base.version());
    }

    static ValidSold validateSold(SoldRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        LotAndVersion base = validateLotAndVersion(request.lotId(), request.version(), errors);
        throwIfErrors(errors);
        return new ValidSold(base.lotId(), base.version());
    }

    static ValidBid validateBid(BidRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        LotAndVersion base = validateLotAndVersion(request.lotId(), request.version(), errors);
        Long amount = asJsonLong(request.amount());
        if (amount == null) {
            errors.add(Map.of("field", "amount", "message", "must be an integer"));
        }
        throwIfErrors(errors);
        return new ValidBid(base.lotId(), base.version(), amount);
    }

    /**
     * Reads the optional put-up body {@code {"playerId": ...}} (FEAT-024 BR-1). Returns {@code null} for a random pick:
     * no body, a non-JSON Content-Type (ignored as before, FEAT-007), JSON {@code null}, or a missing/null
     * {@code playerId}. A JSON integer or a string of digits is the chosen id; any other string, a non-positive or
     * out-of-range id returns {@link #NO_SUCH_PLAYER} so the service answers 404 {@code PLAYER_NOT_FOUND} after the
     * owner/LIVE/lot checks. Malformed JSON, a non-object body or another JSON type for {@code playerId} is 400.
     */
    static Long validatePutUp(JsonMapper mapper, String contentType, String body) {
        if (body == null || body.isBlank() || !isJson(contentType)) {
            return null;
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JacksonException e) {
            throw validationFailed();
        }
        if (root == null || root.isNull() || root.isMissingNode()) {
            return null;
        }
        if (!root.isObject()) {
            throw validationFailed();
        }
        JsonNode playerId = root.get("playerId");
        if (playerId == null || playerId.isNull()) {
            return null;
        }
        if (playerId.isIntegralNumber()) {
            return playerId.canConvertToLong() && playerId.longValue() > 0 ? playerId.longValue() : NO_SUCH_PLAYER;
        }
        if (playerId.isString()) {
            String raw = playerId.stringValue();
            return PLAYER_ID.matcher(raw).matches() ? Long.parseLong(raw) : NO_SUCH_PLAYER;
        }
        List<Map<String, String>> errors = new ArrayList<>();
        errors.add(Map.of("field", "playerId", "message", "must be an integer"));
        throwIfErrors(errors);
        return null;
    }

    private static boolean isJson(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        try {
            MediaType type = MediaType.parseMediaType(contentType);
            return "application".equals(type.getType())
                    && ("json".equals(type.getSubtype()) || "json".equals(type.getSubtypeSuffix()));
        } catch (InvalidMediaTypeException e) {
            return false;
        }
    }

    private static ApiException validationFailed() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.");
    }

    private static LotAndVersion validateLotAndVersion(
            Object rawLotId, Object rawVersion, List<Map<String, String>> errors) {
        String lotId = null;
        if (rawLotId instanceof String s && !s.isBlank()) {
            lotId = s;
        } else {
            errors.add(Map.of("field", "lotId", "message", "must be a non-blank string"));
        }

        Long version = asJsonLong(rawVersion);
        if (version == null || version < 0) {
            errors.add(Map.of("field", "version", "message", "must be an integer greater than or equal to 0"));
        }
        return new LotAndVersion(lotId, version);
    }

    private static void throwIfErrors(List<Map<String, String>> errors) {
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                    .withProperty("fieldErrors", List.copyOf(errors));
        }
    }

    /** Accepts only JSON integer tokens fitting in 64-bit signed {@code long}; rejects decimals, strings and BigInteger. */
    private static Long asJsonLong(Object raw) {
        if (raw instanceof Integer i) {
            return i.longValue();
        }
        if (raw instanceof Long l) {
            return l;
        }
        return null;
    }
}
