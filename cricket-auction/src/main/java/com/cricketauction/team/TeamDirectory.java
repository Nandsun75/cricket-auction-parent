package com.cricketauction.team;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only public API of the {@code team} module (FEAT-003 BR-13, ADR-0023).
 * Used by {@code bidding} and {@code player}.
 */
public interface TeamDirectory {

    /** Lists all teams of an auction in creation order. */
    List<TeamSummary> findByAuctionId(long auctionId);

    /** Finds a team belonging to the given auction. */
    Optional<TeamSummary> findById(long auctionId, long teamId);

    /** Finds the team owned by {@code ownerUserId} in the given auction, if any. */
    Optional<TeamSummary> findByAuctionAndOwner(long auctionId, long ownerUserId);

    /** Batch lookup returning teams keyed by team id in a single query. */
    Map<Long, TeamSummary> findByIds(Collection<Long> ids);

    /** Returns all teams of an auction keyed by team id in a single query. */
    Map<Long, TeamSummary> findAll(long auctionId);
}
