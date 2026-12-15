package com.cricketauction.bidding.internal;

import com.cricketauction.player.PlayerStatusCounts;

/** Payload for the {@code player-available} SSE event (FEAT-018 BR-3, FEAT-019). */
record PlayerAvailableEventPayload(
        long seq,
        long playerId,
        PlayerStatusCounts counts) {
}
