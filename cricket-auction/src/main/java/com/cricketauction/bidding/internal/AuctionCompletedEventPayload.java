package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.player.PlayerStatusCounts;
import java.time.Instant;

/** Payload for the {@code auction-completed} SSE event (FEAT-018 BR-3). */
record AuctionCompletedEventPayload(
        long seq,
        AuctionStatus auctionStatus,
        Instant completedAt,
        PlayerStatusCounts counts) {
}
