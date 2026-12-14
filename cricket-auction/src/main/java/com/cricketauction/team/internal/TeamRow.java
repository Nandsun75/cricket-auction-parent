package com.cricketauction.team.internal;

import com.cricketauction.team.OwnerStatus;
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
        long version,
        Instant createdAt,
        Instant updatedAt) {

    TeamSummary toSummary() {
        return new TeamSummary(id, name, null, ownerUserId, ownerStatus);
    }
}
