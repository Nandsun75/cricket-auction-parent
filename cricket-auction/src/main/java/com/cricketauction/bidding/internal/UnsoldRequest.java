package com.cricketauction.bidding.internal;

/**
 * Body of {@code POST /api/v1/auctions/{id}/lots/current/unsold} (FEAT-007 BR-9).
 * Fields are {@code Object} so wrong JSON types are rejected without coercion (FEAT-002 BR-12).
 */
record UnsoldRequest(Object lotId, Object version) {
}
