package com.cricketauction.team.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only {@link TeamDirectory} backed by {@code team_team} (FEAT-003 BR-13, ADR-0023; logoUrl FEAT-014). */
@Service
class DefaultTeamDirectory implements TeamDirectory {

    private final TeamRepository repository;
    private final AuctionDirectory auctionDirectory;

    DefaultTeamDirectory(TeamRepository repository, AuctionDirectory auctionDirectory) {
        this.repository = repository;
        this.auctionDirectory = auctionDirectory;
    }

    @Override
    @Transactional(readOnly = true)
    public List<TeamSummary> findByAuctionId(long auctionId) {
        List<TeamRow> rows = repository.findByAuctionIdOrderByIdAsc(auctionId);
        if (rows.isEmpty()) {
            return List.of();
        }
        String publicId = rows.stream().anyMatch(r -> r.logoKey() != null)
                ? auctionDirectory.findById(auctionId).publicId()
                : null;
        return rows.stream().map(row -> row.toSummary(publicId)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TeamSummary> findById(long auctionId, long teamId) {
        return repository.findByIdAndAuctionId(teamId, auctionId)
                .map(row -> row.toSummary(row.logoKey() != null ? auctionDirectory.findById(auctionId).publicId() : null));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TeamSummary> findByAuctionAndOwner(long auctionId, long ownerUserId) {
        return repository.findByAuctionIdAndOwnerUserId(auctionId, ownerUserId)
                .map(row -> row.toSummary(row.logoKey() != null ? auctionDirectory.findById(auctionId).publicId() : null));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, TeamSummary> findByIds(Collection<Long> ids) {
        List<TeamRow> rows = repository.findByIds(ids);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Set<Long> auctionIdsWithLogo = rows.stream()
                .filter(row -> row.logoKey() != null)
                .map(TeamRow::auctionId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, String> publicIdsByAuction = auctionIdsWithLogo.isEmpty()
                ? Map.of()
                : auctionDirectory.findPublicIdsByIds(auctionIdsWithLogo);
        return rows.stream()
                .map(row -> row.toSummary(publicIdsByAuction.get(row.auctionId())))
                .collect(Collectors.toUnmodifiableMap(TeamSummary::id, Function.identity()));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, TeamSummary> findAll(long auctionId) {
        return findByAuctionId(auctionId).stream()
                .collect(Collectors.toUnmodifiableMap(TeamSummary::id, Function.identity()));
    }
}
