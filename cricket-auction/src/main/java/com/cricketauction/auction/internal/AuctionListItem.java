package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.TeamParticipation;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/**
 * One item in {@code GET /api/v1/auctions} (FEAT-002 BR-17, rev6). {@code actionItems} only on the auctioneer's
 * DRAFT items (FEAT-017 BR-11); {@code null} leaves the key out. {@code imageUrl} is always present, {@code null} without an image (FEAT-025 BR-4).
 */
record AuctionListItem(
        String id,
        String name,
        AuctionStatus status,
        Instant scheduledStartAt,
        Instant startedAt,
        Instant completedAt,
        boolean canManage,
        List<ParticipationRole> myRoles,
        TeamParticipation myTeam,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<ActionItem> actionItems,
        @JsonInclude(JsonInclude.Include.ALWAYS) String imageUrl) {
}
