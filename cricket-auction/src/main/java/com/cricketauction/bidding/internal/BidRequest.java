package com.cricketauction.bidding.internal;

/**
 * Body of {@code POST /api/v1/auctions/{id}/lots/current/bids} (FEAT-023 BR-1).
 * Fields are {@code Object} so wrong JSON types are rejected without coercion (FEAT-002 BR-12).
 */
record BidRequest(Object lotId, Object version, Object amount) {
}
