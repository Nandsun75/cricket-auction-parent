package com.cricketauction.auction;

/**
 * Read-only reference to an auction returned by {@link AuctionGuard} and {@link AuctionDirectory}
 * so other modules never query {@code auction_auction} directly (ADR-0015, ADR-0017, ADR-0021).
 */
public record AuctionRef(
        long id,
        String publicId,
        long ownerUserId,
        AuctionStatus status,
        long minBid,
        long budgetPerTeam,
        int maxPlayersPerTeam) {
}
