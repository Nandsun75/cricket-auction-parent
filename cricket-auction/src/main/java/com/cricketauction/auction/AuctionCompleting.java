package com.cricketauction.auction;

import java.time.Instant;

/**
 * Synchronous Spring event published inside the {@code POST /api/v1/auctions/{id}/complete} transaction
 * after marking the auction COMPLETED (FEAT-010 BR-4). The {@code player} module marks remaining
 * {@code AVAILABLE} players {@code UNSOLD} in the same transaction via {@code @EventListener}.
 *
 * @param auctionId   internal auction id
 * @param completedAt server timestamp of completion used for {@code updated_at}
 */
public record AuctionCompleting(long auctionId, Instant completedAt) {
}
