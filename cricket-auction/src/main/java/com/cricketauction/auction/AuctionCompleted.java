package com.cricketauction.auction;

import java.time.Instant;

/**
 * Published after the commit of a successful {@code POST /api/v1/auctions/{id}/complete} (FEAT-010 BR-4).
 *
 * @param auctionId   internal auction id
 * @param startedAt   when the auction started
 * @param completedAt server time of the Complete
 */
public record AuctionCompleted(long auctionId, Instant startedAt, Instant completedAt) {
}
