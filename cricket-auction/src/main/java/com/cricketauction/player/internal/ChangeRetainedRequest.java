package com.cricketauction.player.internal;

/**
 * Body of {@code PUT /api/v1/auctions/{id}/teams/{teamId}/retained/{playerId}} (FEAT-027). Fields are
 * {@code Object} so wrong JSON types are reported by {@link RetentionValidator} without coercion.
 */
record ChangeRetainedRequest(Object price, Object captaincy) {
}
