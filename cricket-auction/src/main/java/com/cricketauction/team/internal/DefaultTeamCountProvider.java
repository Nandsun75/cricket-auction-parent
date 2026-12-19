package com.cricketauction.team.internal;

import com.cricketauction.auction.TeamCountProvider;
import java.util.Collection;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Real {@link TeamCountProvider} backed by {@code team_team} (FEAT-003 BR-13, ADR-0015). */
@Service
class DefaultTeamCountProvider implements TeamCountProvider {

    private final TeamRepository repository;

    DefaultTeamCountProvider(TeamRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public int countTeams(long auctionId) {
        return repository.countByAuctionId(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public OwnerStatusCounts ownerStatusCounts(long auctionId) {
        return repository.ownerStatusCounts(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public long highestTeamSpend(long auctionId) {
        return repository.highestSpend(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, OwnerStatusCounts> ownerStatusCountsByAuction(Collection<Long> auctionIds) {
        return repository.ownerStatusCountsByAuction(auctionIds);
    }
}
