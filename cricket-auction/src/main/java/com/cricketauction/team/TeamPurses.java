package com.cricketauction.team;

import java.util.List;

/**
 * Public purse SPI of the {@code team} module for {@code bidding} (FEAT-006 BR-3, BR-5, ADR-0021) and for
 * {@code player} retentions (FEAT-027, ADR-0027).
 */
public interface TeamPurses {

    /**
     * Atomically records a player purchase against a team's purse within the caller's active sale
     * transaction, throwing {@link PurseCheckFailedException} if the team lacks budget or squad capacity.
     */
    TeamPurse recordPurchase(long auctionId, long teamId, long price);

    /**
     * Atomically gives back a recorded purchase within the caller's active transaction: {@code spent} drops by
     * {@code price} and the squad by one player (FEAT-027 BR-7, release or change of a retained player).
     * Throws {@link IllegalStateException} when the team does not hold such a purchase (spent below {@code price}
     * or an empty squad), which would mean the caller's records disagree with the purse.
     */
    TeamPurse refundPurchase(long auctionId, long teamId, long price);

    /**
     * Returns all teams of an auction with their remaining purse and squad counts in creation order
     * ({@code id ASC}) in a single team query.
     */
    List<TeamPurseSummary> pursesOf(long auctionId);
}
