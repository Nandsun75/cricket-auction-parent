package com.cricketauction.auction;

/**
 * Synchronous Spring event published inside the {@code DELETE /api/v1/auctions/{id}} transaction before
 * removing the auction row (ADR-0018, FEAT-002 BR-15). Team and player modules delete their rows in the
 * same transaction via {@code @EventListener}.
 */
public record AuctionDeleting(long auctionId) {
}
