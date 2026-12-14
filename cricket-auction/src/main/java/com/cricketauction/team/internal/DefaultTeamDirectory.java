package com.cricketauction.team.internal;

import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only {@link TeamDirectory} backed by {@code team_team} (FEAT-003 BR-13, ADR-0023). */
@Service
class DefaultTeamDirectory implements TeamDirectory {

    private final TeamRepository repository;

    DefaultTeamDirectory(TeamRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<TeamSummary> findByAuctionId(long auctionId) {
        return repository.findByAuctionIdOrderByIdAsc(auctionId).stream()
                .map(TeamRow::toSummary)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TeamSummary> findById(long auctionId, long teamId) {
        return repository.findByIdAndAuctionId(teamId, auctionId)
                .map(TeamRow::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TeamSummary> findByAuctionAndOwner(long auctionId, long ownerUserId) {
        return repository.findByAuctionIdAndOwnerUserId(auctionId, ownerUserId)
                .map(TeamRow::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, TeamSummary> findByIds(Collection<Long> ids) {
        return repository.findByIds(ids).stream()
                .map(TeamRow::toSummary)
                .collect(Collectors.toUnmodifiableMap(TeamSummary::id, Function.identity()));
    }
}
