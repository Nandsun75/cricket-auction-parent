package com.cricketauction.bidding.internal;

import java.time.Instant;
import java.util.List;

/** Current open lot snapshot in {@link LiveStateResponse} (FEAT-007 BR-6). */
record LiveLotResponse(
        String lotId,
        LivePlayerResponse player,
        long openingPrice,
        Long currentPrice,
        Long leadingTeamId,
        long version,
        LotState state,
        Instant openedAt,
        List<LiveBidResponse> bids,
        List<Long> bidOptions,
        long currentRaise) {
}
