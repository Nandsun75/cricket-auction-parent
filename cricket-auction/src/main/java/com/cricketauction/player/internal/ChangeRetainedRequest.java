package com.cricketauction.player.internal;

import java.util.Map;

/**
 * Body of {@code PUT /api/v1/auctions/{id}/teams/{teamId}/retained/{playerId}} (FEAT-027). Fields are
 * {@code Object} so wrong JSON types are reported by {@link RetentionValidator} without coercion.
 * {@code captaincyPresent} tells a missing {@code captaincy} key (keep the badge) from an explicit
 * {@code null} (clear it), FEAT-028 Q44.
 */
record ChangeRetainedRequest(Object price, Object captaincy, boolean captaincyPresent) {

    /** A body whose {@code captaincy} key is present (possibly {@code null}). */
    ChangeRetainedRequest(Object price, Object captaincy) {
        this(price, captaincy, true);
    }

    static ChangeRetainedRequest from(Map<String, Object> body) {
        return new ChangeRetainedRequest(body.get("price"), body.get("captaincy"), body.containsKey("captaincy"));
    }
}
