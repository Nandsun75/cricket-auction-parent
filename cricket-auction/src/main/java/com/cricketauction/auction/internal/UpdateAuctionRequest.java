package com.cricketauction.auction.internal;

/**
 * Body of {@code PUT /api/v1/auctions/{id}}. Full replacement including {@code version} (FEAT-002 BR-13).
 * Fields are {@code Object} so wrong JSON types are rejected without coercion (BR-12). A missing or {@code null}
 * {@code maxRetainedPerTeam} turns retentions off (FEAT-027 BR-1).
 */
record UpdateAuctionRequest(
        Object name,
        Object scheduledStartAt,
        Object budgetPerTeam,
        Object minPlayersPerTeam,
        Object maxPlayersPerTeam,
        Object minBid,
        Object bidIncrement,
        Object bidSlabs,
        Object version,
        Object maxRetainedPerTeam) {

    /** Body without {@code maxRetainedPerTeam} (retentions off). */
    UpdateAuctionRequest(
            Object name,
            Object scheduledStartAt,
            Object budgetPerTeam,
            Object minPlayersPerTeam,
            Object maxPlayersPerTeam,
            Object minBid,
            Object bidIncrement,
            Object bidSlabs,
            Object version) {
        this(name, scheduledStartAt, budgetPerTeam, minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement,
                bidSlabs, version, null);
    }
}
