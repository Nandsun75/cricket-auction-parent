package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Default {@link AuctionGuard} implementation enforcing row locks, ownership and the edit matrix
 * (ADR-0015 and rev5/rev6 amendments).
 */
@Service
class DefaultAuctionGuard implements AuctionGuard {

    private final AuctionRepository repository;

    DefaultAuctionGuard(AuctionRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AuctionRef lockForChange(String publicId, long actingUserId, ChangeScope scope) {
        AuctionRow row = repository.findByPublicIdForShare(publicId)
                .orElseThrow(DefaultAuctionGuard::notFound);
        return checkAndReturn(row, actingUserId, scope);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AuctionRef lockForAdd(String publicId, long actingUserId, ChangeScope scope) {
        AuctionRow row = repository.findByPublicIdForUpdate(publicId)
                .orElseThrow(DefaultAuctionGuard::notFound);
        return checkAndReturn(row, actingUserId, scope);
    }

    private static AuctionRef checkAndReturn(AuctionRow row, long actingUserId, ChangeScope scope) {
        if (scope == ChangeScope.TEAM_OWNER_RESPONSE) {
            return row.toRef();
        }
        if (row.ownerUserId() != actingUserId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_AUCTION_OWNER",
                    "Only the auction owner can perform this action.");
        }
        AuctionStatus status = row.status();
        switch (scope) {
            case AUCTION_SETTINGS, TEAMS, PLAYER_BULK_UPLOAD, RETENTIONS -> {
                if (status != AuctionStatus.DRAFT) {
                    FinalLog.event("lifecycle", "edit.rejected", "scope=" + scope + " status=" + status);
                    throw new ApiException(HttpStatus.CONFLICT, "AUCTION_LOCKED",
                            "Auction can no longer be edited in status " + status + ".");
                }
            }
            case PLAYERS -> {
                if (status == AuctionStatus.COMPLETED) {
                    FinalLog.event("lifecycle", "edit.rejected", "scope=" + scope + " status=" + status);
                    throw new ApiException(HttpStatus.CONFLICT, "AUCTION_LOCKED",
                            "Completed auction cannot be edited.");
                }
            }
            case LOTS -> {
                if (status != AuctionStatus.LIVE) {
                    FinalLog.event("lifecycle", "edit.rejected", "scope=" + scope + " status=" + status);
                    throw new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_LIVE",
                            "This action is only allowed while the auction is LIVE.");
                }
            }
            case TEAM_OWNER_RESPONSE -> {
                // handled above
            }
        }
        return row.toRef();
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found.");
    }
}
