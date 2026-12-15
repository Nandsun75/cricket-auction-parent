package com.cricketauction.bidding.internal;

import com.cricketauction.player.PlayerStatusCounts;
import java.util.List;

/** Payload for the {@code bid} SSE event (FEAT-018 BR-3). */
record BidEventPayload(
        long seq,
        LiveBidResponse bid,
        LiveLotResponse lot,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts) {
}
