package com.cricketauction.bidding.internal;

import com.cricketauction.common.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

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
