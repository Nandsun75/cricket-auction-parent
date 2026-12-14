package com.cricketauction.player.internal;

import com.cricketauction.auction.PlayerCountProvider;
import java.util.Collection;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link PlayerCountProvider} implementation backed by {@link PlayerRepository} (FEAT-004 BR-11). */
@Service
class DefaultPlayerCountProvider implements PlayerCountProvider {

    private final PlayerRepository repository;

    DefaultPlayerCountProvider(PlayerRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public int countAvailablePlayers(long auctionId) {
        return repository.countAvailable(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, Integer> countAvailablePlayersByAuction(Collection<Long> auctionIds) {
        return repository.countAvailableByAuction(auctionIds);
    }

    @Override
    public boolean isBulkUploadRunning(long auctionId) {
        return false;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasPlayerInBidding(long auctionId) {
        return repository.hasInBidding(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public BasePriceViolations basePriceViolations(long auctionId, long minBid, long budgetPerTeam) {
        return repository.basePriceViolations(auctionId, minBid, budgetPerTeam);
    }
}
