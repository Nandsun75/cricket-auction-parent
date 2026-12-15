package com.cricketauction.bidding;

/**
 * Public SSE broadcast hooks of the {@code bidding} module (FEAT-018, FEAT-019).
 */
public interface LiveEventPublisher {

    /** Broadcasts a {@code player-available} SSE event for a player returned to the AVAILABLE pool. */
    void publishPlayerAvailable(long auctionId, long playerId);
}
