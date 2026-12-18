package com.cricketauction.auction.internal;

import com.cricketauction.auth.AuctionOwnership;
import java.util.Collection;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Tells the guest clean-up of {@code auth} which guests own an auction, so they are kept (FEAT-029 BR-6). */
@Component
class AuctionOwnershipProvider implements AuctionOwnership {

    private final AuctionRepository repository;

    AuctionOwnershipProvider(AuctionRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<Long> ownersWithAuctions(Collection<Long> userIds) {
        return repository.findOwnersAmong(userIds);
    }
}
