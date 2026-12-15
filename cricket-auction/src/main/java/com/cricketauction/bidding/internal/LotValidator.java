package com.cricketauction.bidding.internal;

import com.cricketauction.common.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** Strict JSON type and value validator for lot action payloads (FEAT-007 BR-9). */
final class LotValidator {

    record ValidUnsold(String lotId, long version) {
    }

    private LotValidator() {
    }

    static ValidUnsold validateUnsold(UnsoldRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();

        String lotId = null;
        if (request.lotId() instanceof String s && !s.isBlank()) {
            lotId = s;
        } else {
            errors.add(Map.of("field", "lotId", "message", "must be a non-blank string"));
        }

        Long version = asJsonLong(request.version());
        if (version == null || version < 0) {
            errors.add(Map.of("field", "version", "message", "must be an integer greater than or equal to 0"));
        }

        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                    .withProperty("fieldErrors", List.copyOf(errors));
        }
        return new ValidUnsold(lotId, version);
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
