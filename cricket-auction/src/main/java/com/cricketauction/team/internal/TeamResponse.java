package com.cricketauction.team.internal;

import com.cricketauction.auth.UserSummary;
import com.cricketauction.team.OwnerStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * Team JSON response (FEAT-003 BR-7, API Contract).
 * {@code owner.phoneMasked} is omitted unless the caller is the auctioneer or that team's owner.
 */
record TeamResponse(
        long id,
        String auctionId,
        String name,
        OwnerResponse owner,
        String logoUrl,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    record OwnerResponse(
            String name,
            OwnerStatus status,
            @JsonInclude(JsonInclude.Include.NON_NULL) String phoneMasked) {
    }

    static TeamResponse from(String auctionPublicId, TeamRow row, UserSummary owner, boolean showPhoneMasked) {
        String displayName = (owner.lastName() == null || owner.lastName().isBlank())
                ? owner.firstName()
                : owner.firstName() + " " + owner.lastName();
        String phoneMasked = showPhoneMasked ? owner.phoneMasked() : null;
        return new TeamResponse(
                row.id(),
                auctionPublicId,
                row.name(),
                new OwnerResponse(displayName, row.ownerStatus(), phoneMasked),
                row.logoUrl(auctionPublicId),
                row.version(),
                row.createdAt(),
                row.updatedAt());
    }
}
