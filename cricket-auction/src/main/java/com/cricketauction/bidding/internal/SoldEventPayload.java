package com.cricketauction.bidding.internal;

import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurse;
import java.util.List;

/** Payload for the {@code sold} SSE event (FEAT-018 BR-3). */
record SoldEventPayload(
        long seq,
        SaleSummary sale,
        TeamPurse purse,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts) {
}
