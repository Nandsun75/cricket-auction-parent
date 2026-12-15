package com.cricketauction.bidding.internal;

import com.cricketauction.player.PlayerStatusCounts;
import java.util.List;

/** Payload for {@code lot-opened} and {@code lot-restarted} SSE events (FEAT-018 BR-3). */
record LotEventPayload(
        long seq,
        LiveLotResponse lot,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts) {
}
