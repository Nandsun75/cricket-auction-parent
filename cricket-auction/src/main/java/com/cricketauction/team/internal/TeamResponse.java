package com.cricketauction.team.internal;

import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamPurse;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * Team JSON response (FEAT-003 BR-7, FEAT-006 BR-2, API Contract).
 * {@code owner.phoneMasked} is omitted unless the caller is the auctioneer or that team's owner.
 * {@code purse} is omitted while the auction is in {@code DRAFT} and included in {@code LIVE} and {@code COMPLETED}.
 */
record TeamResponse(
        long id,
        String auctionId,
        String name,
        OwnerResponse owner,
        String logoUrl,
        @JsonInclude(JsonInclude.Include.NON_NULL) TeamPurse purse,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    record OwnerResponse(
            String name,
            OwnerStatus status,
            @JsonInclude(JsonInclude.Include.NON_NULL) String phoneMasked) {
    }

    static TeamResponse from(AuctionRef auction, TeamRow row, UserSummary owner, boolean showPhoneMasked) {
        String displayName = (owner.lastName() == null || owner.lastName().isBlank())
                ? owner.firstName()
                : owner.firstName() + " " + owner.lastName();
        String phoneMasked = showPhoneMasked ? owner.phoneMasked() : null;
        TeamPurse purse = auction.status() == AuctionStatus.DRAFT
                ? null
                : TeamPurse.of(auction.budgetPerTeam(), row.spent(), row.squadSize(), auction.maxPlayersPerTeam());
        return new TeamResponse(
                row.id(),
                auction.publicId(),
                row.name(),
                new OwnerResponse(displayName, row.ownerStatus(), phoneMasked),
                row.logoUrl(auction.publicId()),
                purse,
                row.version(),
                row.createdAt(),
                row.updatedAt());
    }
}
