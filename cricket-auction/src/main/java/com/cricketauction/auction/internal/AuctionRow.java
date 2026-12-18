package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import java.time.Instant;

/** Internal database projection of a row in {@code auction_auction}. */
record AuctionRow(
        long id,
        long ownerUserId,
        String name,
        String publicId,
        Instant scheduledStartAt,
        Instant startedAt,
        Instant completedAt,
        AuctionStatus status,
        long budgetPerTeam,
        int minPlayersPerTeam,
        int maxPlayersPerTeam,
        long minBid,
        long bidIncrement,
        long version,
        Instant createdAt,
        Instant updatedAt,
        Integer maxRetainedPerTeam) {

    /** Row without retentions ({@code maxRetainedPerTeam = null}), as before FEAT-027. */
    AuctionRow(
            long id,
            long ownerUserId,
            String name,
            String publicId,
            Instant scheduledStartAt,
            Instant startedAt,
            Instant completedAt,
            AuctionStatus status,
            long budgetPerTeam,
            int minPlayersPerTeam,
            int maxPlayersPerTeam,
            long minBid,
            long bidIncrement,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        this(id, ownerUserId, name, publicId, scheduledStartAt, startedAt, completedAt, status, budgetPerTeam,
                minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement, version, createdAt, updatedAt, null);
    }

    AuctionRef toRef() {
        return new AuctionRef(id, publicId, ownerUserId, status, minBid, budgetPerTeam, maxPlayersPerTeam);
    }
}
