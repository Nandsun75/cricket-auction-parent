package com.cricketauction.auction;

import java.util.Collection;
import java.util.Map;

/**
 * SPI implemented by the {@code team} module so {@code auction} can read team and owner counts
 * without creating a module dependency cycle (ADR-0015 and rev6 amendments).
 */
public interface TeamCountProvider {

    int countTeams(long auctionId);

    default OwnerStatusCounts ownerStatusCounts(long auctionId) {
        return OwnerStatusCounts.ZERO;
    }

    /** The largest {@code spent} of any team of the auction, 0 if none (FEAT-027 BR-9, ADR-0027). */
    default long highestTeamSpend(long auctionId) {
        return 0L;
    }

    default Map<Long, OwnerStatusCounts> ownerStatusCountsByAuction(Collection<Long> auctionIds) {
        return Map.of();
    }

    record OwnerStatusCounts(int accepted, int pending, int rejected) {
        public static final OwnerStatusCounts ZERO = new OwnerStatusCounts(0, 0, 0);
    }
}
