package com.cricketauction.auction;

import java.util.Collection;
import java.util.Map;

/**
 * SPI implemented by the {@code player} module so {@code auction} can check player counts, running
 * bulk uploads, in-bidding state, base-price range violations and retained players without a cycle (ADR-0015,
 * ADR-0021, ADR-0027).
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

    /** Retained players of the auction (FEAT-027 BR-8, ADR-0027): the Start check needs that many fewer players. */
    default int countRetainedPlayers(long auctionId) {
        return 0;
    }

    /** Retained players per auction for a page of auctions; missing ids count 0 (FEAT-027 BR-8). */
    default Map<Long, Integer> countRetainedPlayersByAuction(Collection<Long> auctionIds) {
        return Map.of();
    }

    /** The largest number of players any one team of the auction has retained, 0 if none (FEAT-027 BR-9). */
    default int highestRetainedCountPerTeam(long auctionId) {
        return 0;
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
