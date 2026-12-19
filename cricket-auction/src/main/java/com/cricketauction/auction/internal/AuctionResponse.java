package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.AuctionTiming;
import com.cricketauction.auction.BidSlab;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/**
 * Single-auction response for create, view and edit (FEAT-002 API Contract). {@code startReadiness} and
 * {@code actionItems} are set on {@code GET} only (FEAT-017); {@code startedEarly} only on Start (FEAT-008).
 * {@code maxRetainedPerTeam} is always present, {@code null} when retentions are off (FEAT-027 BR-1).
 */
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
        AuctionTiming timing,
        @JsonInclude(JsonInclude.Include.NON_NULL) StartReadiness startReadiness,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<ActionItem> actionItems,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean startedEarly,
        @JsonInclude(JsonInclude.Include.ALWAYS) Integer maxRetainedPerTeam,
        @JsonInclude(JsonInclude.Include.ALWAYS) String imageUrl) {

    /** Response without an image ({@code imageUrl = null}), as before FEAT-025. */
    AuctionResponse(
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
            AuctionTiming timing,
            StartReadiness startReadiness,
            List<ActionItem> actionItems,
            Boolean startedEarly,
            Integer maxRetainedPerTeam) {
        this(id, name, status, budgetPerTeam, minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement, bidSlabs,
                version, createdAt, updatedAt, canManage, timing, startReadiness, actionItems, startedEarly,
                maxRetainedPerTeam, null);
    }

    /** Response without retentions ({@code maxRetainedPerTeam = null}). */
    AuctionResponse(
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
            AuctionTiming timing,
            StartReadiness startReadiness,
            List<ActionItem> actionItems,
            Boolean startedEarly) {
        this(id, name, status, budgetPerTeam, minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement, bidSlabs,
                version, createdAt, updatedAt, canManage, timing, startReadiness, actionItems, startedEarly, null, null);
    }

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
                AuctionTiming.of(row.status(), row.scheduledStartAt(), row.startedAt(), row.completedAt(), now),
                null,
                null,
                null,
                row.maxRetainedPerTeam(),
                row.imageUrl());
    }

    /**
     * Adds the DRAFT-only {@code startReadiness} and the auctioneer-only {@code actionItems} of the auction GET
     * (FEAT-017 BR-10, BR-11); {@code null} leaves the key out.
     */
    AuctionResponse withStart(StartReadiness readiness, List<ActionItem> items) {
        return new AuctionResponse(id, name, status, budgetPerTeam, minPlayersPerTeam, maxPlayersPerTeam, minBid,
                bidIncrement, bidSlabs, version, createdAt, updatedAt, canManage, timing, readiness,
                items == null ? null : List.copyOf(items), startedEarly, maxRetainedPerTeam, imageUrl);
    }

    /** Adds {@code startedEarly}, present only in the Start response (FEAT-008 BR-6). */
    AuctionResponse withStartedEarly(boolean early) {
        return new AuctionResponse(id, name, status, budgetPerTeam, minPlayersPerTeam, maxPlayersPerTeam, minBid,
                bidIncrement, bidSlabs, version, createdAt, updatedAt, canManage, timing, startReadiness,
                actionItems, early, maxRetainedPerTeam, imageUrl);
    }
}
