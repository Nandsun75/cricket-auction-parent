package com.cricketauction.bidding.internal;

import java.time.Instant;

/** Single bid entry in {@link LiveLotResponse#bids()} (FEAT-007 BR-6). */
record LiveBidResponse(
        long seq,
        long teamId,
        long amount,
        Instant at) {
}
