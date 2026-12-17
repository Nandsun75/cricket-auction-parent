package com.cricketauction.bidding.internal;

import com.cricketauction.player.PlayerStatusCounts;
import java.util.List;

/** Payload for the {@code unsold} SSE event (FEAT-018 BR-3). */
record UnsoldEventPayload(
        long seq,
        long playerId,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts) {
}
