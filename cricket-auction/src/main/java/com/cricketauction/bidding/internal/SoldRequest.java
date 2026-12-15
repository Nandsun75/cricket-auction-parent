package com.cricketauction.bidding.internal;

/**
 * Body of {@code POST /api/v1/auctions/{id}/lots/current/sold} (FEAT-023 BR-6).
 * Fields are {@code Object} so wrong JSON types are rejected without coercion (FEAT-002 BR-12).
 */
record SoldRequest(Object lotId, Object version) {
}
