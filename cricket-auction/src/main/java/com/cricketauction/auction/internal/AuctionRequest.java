package com.cricketauction.auction.internal;

/**
 * Body of {@code POST /api/v1/auctions}. Fields are {@code Object} so wrong JSON types are reported by
 * {@link AuctionValidator} without coercion (FEAT-002 BR-12). Unknown fields (such as {@code city},
 * {@code status}, {@code version}) are ignored.
 */
record AuctionRequest(
        Object name,
        Object scheduledStartAt,
        Object budgetPerTeam,
        Object minPlayersPerTeam,
        Object maxPlayersPerTeam,
        Object minBid,
        Object bidIncrement,
        Object bidSlabs) {
}
