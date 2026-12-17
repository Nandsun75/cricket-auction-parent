package com.cricketauction.team;

import java.util.List;

/**
 * Public purse SPI of the {@code team} module for {@code bidding} (FEAT-006 BR-3, BR-5, ADR-0021).
 */
public interface TeamPurses {

    /**
     * Atomically records a player purchase against a team's purse within the caller's active sale
     * transaction, throwing {@link PurseCheckFailedException} if the team lacks budget or squad capacity.
     */
    TeamPurse recordPurchase(long auctionId, long teamId, long price);

    /**
     * Returns all teams of an auction with their remaining purse and squad counts in creation order
     * ({@code id ASC}) in a single team query.
     */
    List<TeamPurseSummary> pursesOf(long auctionId);
}
