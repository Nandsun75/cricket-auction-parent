package com.cricketauction.player.internal;

/**
 * Body of {@code POST /api/v1/auctions/{id}/teams/{teamId}/retained} (FEAT-027). Fields are {@code Object} so wrong
 * JSON types are reported by {@link RetentionValidator} without coercion.
 */
record RetainPlayerRequest(Object playerId, Object price, Object captaincy) {
}
