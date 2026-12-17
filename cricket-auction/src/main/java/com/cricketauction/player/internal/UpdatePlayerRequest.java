package com.cricketauction.player.internal;

/**
 * Body of {@code PUT /api/v1/auctions/{id}/players/{playerId}}. Full replacement including {@code version}
 * (FEAT-004 BR-6). Fields are {@code Object} so wrong JSON types are rejected without coercion (BR-5).
 */
record UpdatePlayerRequest(
        Object firstName,
        Object lastName,
        Object role,
        Object phone,
        Object basePrice,
        Object version) {
}
