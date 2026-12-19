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
        Integer maxRetainedPerTeam,
        String imageKey) {

    /** Row without an image ({@code imageKey = null}), as before FEAT-025. */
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
            Instant updatedAt,
            Integer maxRetainedPerTeam) {
        this(id, ownerUserId, name, publicId, scheduledStartAt, startedAt, completedAt, status, budgetPerTeam,
                minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement, version, createdAt, updatedAt,
                maxRetainedPerTeam, null);
    }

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
                minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement, version, createdAt, updatedAt, null, null);
    }

    /** {@code imageUrl} of this auction; the {@code v} parameter changes on every replacement (FEAT-025 BR-4). */
    String imageUrl() {
        if (imageKey == null) {
            return null;
        }
        String file = imageKey.substring(imageKey.lastIndexOf('/') + 1);
        String version = file.contains(".") ? file.substring(0, file.lastIndexOf('.')) : file;
        return "/api/v1/auctions/" + publicId + "/image?v=" + version;
    }

    AuctionRef toRef() {
        return new AuctionRef(id, publicId, ownerUserId, status, minBid, budgetPerTeam, maxPlayersPerTeam);
    }
}
