package com.cricketauction.auction;

import java.util.Collection;
import java.util.Map;

/**
 * SPI implemented by the {@code player} module so {@code auction} can check player counts, running
 * bulk uploads, in-bidding state, and base-price range violations without a cycle (ADR-0015, ADR-0021).
 */
public interface PlayerCountProvider {

    int countAvailablePlayers(long auctionId);

    /** Counts only players strictly in {@code AVAILABLE} status (used by Complete, FEAT-010 BR-4). */
    default int countPlayersWithStatusAvailable(long auctionId) {
        return 0;
    }

    default Map<Long, Integer> countAvailablePlayersByAuction(Collection<Long> auctionIds) {
        return Map.of();
    }

    boolean isBulkUploadRunning(long auctionId);

    default boolean hasPlayerInBidding(long auctionId) {
        return false;
    }

    default BasePriceViolations basePriceViolations(long auctionId, long minBid, long budgetPerTeam) {
        return BasePriceViolations.NONE;
    }

    record BasePriceViolations(int belowMinBid, int aboveBudget) {
        public static final BasePriceViolations NONE = new BasePriceViolations(0, 0);

        public boolean hasViolations() {
            return belowMinBid > 0 || aboveBudget > 0;
        }
    }
}
