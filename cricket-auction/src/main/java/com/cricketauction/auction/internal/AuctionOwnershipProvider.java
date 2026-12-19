package com.cricketauction.auction.internal;

import com.cricketauction.auth.AuctionOwnership;
import com.cricketauction.auth.LiveAuctionOwnership;
import java.util.Collection;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tells the guest clean-up of {@code auth} which guests own an auction, so they are kept (FEAT-029 BR-6), and a
 * guest merge whether a user owns a LIVE auction (FEAT-030 BR-4).
 */
@Component
class AuctionOwnershipProvider implements AuctionOwnership, LiveAuctionOwnership {

    private final AuctionRepository repository;

    AuctionOwnershipProvider(AuctionRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Long> ownersWithAuctions(Collection<Long> userIds) {
        return repository.findOwnersAmong(userIds);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean ownsLiveAuction(long userId) {
        return repository.findLivePublicIdByOwner(userId).isPresent();
    }
}
