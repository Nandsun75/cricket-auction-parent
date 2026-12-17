package com.cricketauction.player.internal;

/**
 * Body of {@code POST /api/v1/auctions/{id}/players}. Fields are {@code Object} so wrong JSON types are
 * rejected by {@link PlayerValidator} without coercion (FEAT-004 BR-5). Unknown fields are ignored.
 */
record CreatePlayerRequest(
        Object firstName,
        Object lastName,
        Object role,
        Object phone,
        Object basePrice) {
}
