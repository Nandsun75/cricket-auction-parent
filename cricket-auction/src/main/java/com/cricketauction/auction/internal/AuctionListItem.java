package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.TeamParticipation;
import java.time.Instant;
import java.util.List;

/** One item in {@code GET /api/v1/auctions} (FEAT-002 BR-17, rev6). */
record AuctionListItem(
        String id,
        String name,
        AuctionStatus status,
        Instant scheduledStartAt,
        Instant startedAt,
        Instant completedAt,
        boolean canManage,
        List<ParticipationRole> myRoles,
        TeamParticipation myTeam) {
}
