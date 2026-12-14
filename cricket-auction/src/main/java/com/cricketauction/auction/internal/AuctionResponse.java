package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.AuctionTiming;
import com.cricketauction.auction.BidSlab;
import java.time.Instant;
import java.util.List;

/** Single-auction response for create, view and edit (FEAT-002 API Contract). */
record AuctionResponse(
        String id,
        String name,
        AuctionStatus status,
        long budgetPerTeam,
        int minPlayersPerTeam,
        int maxPlayersPerTeam,
        long minBid,
        long bidIncrement,
        List<BidSlab> bidSlabs,
        long version,
        Instant createdAt,
        Instant updatedAt,
        boolean canManage,
        AuctionTiming timing) {

    static AuctionResponse from(AuctionRow row, List<BidSlab> slabs, boolean canManage, Instant now) {
        return new AuctionResponse(
                row.publicId(),
                row.name(),
                row.status(),
                row.budgetPerTeam(),
                row.minPlayersPerTeam(),
                row.maxPlayersPerTeam(),
                row.minBid(),
                row.bidIncrement(),
                List.copyOf(slabs),
                row.version(),
                row.createdAt(),
                row.updatedAt(),
                canManage,
                AuctionTiming.of(row.status(), row.scheduledStartAt(), row.startedAt(), row.completedAt(), now));
    }
}
