package com.cricketauction.team.internal;

import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamSummary;
import java.time.Instant;

/** Row projection of {@code team_team}. */
record TeamRow(
        long id,
        long auctionId,
        String name,
        long ownerUserId,
        OwnerStatus ownerStatus,
        Instant ownerRespondedAt,
        String logoKey,
        String logoContentType,
        long spent,
        int squadSize,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    String logoUrl(String auctionPublicId) {
        if (logoKey == null || auctionPublicId == null) {
            return null;
        }
        return "/api/v1/auctions/" + auctionPublicId + "/teams/" + id + "/logo";
    }

    TeamSummary toSummary(String auctionPublicId) {
        return new TeamSummary(id, name, logoUrl(auctionPublicId), ownerUserId, ownerStatus);
    }

    TeamPurseSummary toPurseSummary(String auctionPublicId, long budgetPerTeam, int maxPlayersPerTeam) {
        return new TeamPurseSummary(
                id,
                name,
                logoUrl(auctionPublicId),
                ownerUserId,
                budgetPerTeam - spent,
                squadSize,
                maxPlayersPerTeam);
    }
}
