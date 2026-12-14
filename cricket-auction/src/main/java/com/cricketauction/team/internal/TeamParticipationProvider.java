package com.cricketauction.team.internal;

import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.ParticipationProvider;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.TeamParticipation;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reports the auctions where a user owns a team (FEAT-017 BR-8, ADR-0023): every owner status counts,
 * so a declined invitation stays in the owner's list with {@code ownerStatus = REJECTED} (Q41).
 */
@Component
class TeamParticipationProvider implements ParticipationProvider {

    private final TeamRepository repository;

    TeamParticipationProvider(TeamRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuctionParticipation> participations(long userId) {
        return repository.findByOwnerUserId(userId).stream()
                .map(row -> new AuctionParticipation(
                        row.auctionId(),
                        ParticipationRole.TEAM_OWNER,
                        new TeamParticipation(row.id(), row.name(), row.ownerStatus().name())))
                .toList();
    }
}
