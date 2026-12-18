package com.cricketauction.player.internal;

import com.cricketauction.auction.PlayerCountProvider;
import java.util.Collection;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link PlayerCountProvider} backed by {@link PlayerRepository} (FEAT-004 BR-11, FEAT-005 BR-11). */
@Service
class DefaultPlayerCountProvider implements PlayerCountProvider {

    private final PlayerRepository repository;
    private final BulkUploadService bulkUploads;

    DefaultPlayerCountProvider(PlayerRepository repository, BulkUploadService bulkUploads) {
        this.repository = repository;
        this.bulkUploads = bulkUploads;
    }

    @Override
    @Transactional(readOnly = true)
    public int countAvailablePlayers(long auctionId) {
        return repository.countAvailable(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public int countPlayersWithStatusAvailable(long auctionId) {
        return repository.countStatusAvailable(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, Integer> countAvailablePlayersByAuction(Collection<Long> auctionIds) {
        return repository.countAvailableByAuction(auctionIds);
    }

    /** A RUNNING bulk upload job with a fresh heartbeat (FEAT-005 BR-11). */
    @Override
    @Transactional(readOnly = true)
    public boolean isBulkUploadRunning(long auctionId) {
        return bulkUploads.isRunning(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasPlayerInBidding(long auctionId) {
        return repository.hasInBidding(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public int countRetainedPlayers(long auctionId) {
        return repository.countRetained(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, Integer> countRetainedPlayersByAuction(Collection<Long> auctionIds) {
        return repository.countRetainedByAuction(auctionIds);
    }

    @Override
    @Transactional(readOnly = true)
    public int highestRetainedCountPerTeam(long auctionId) {
        return repository.highestRetainedCountPerTeam(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public BasePriceViolations basePriceViolations(long auctionId, long minBid, long budgetPerTeam) {
        return repository.basePriceViolations(auctionId, minBid, budgetPerTeam);
    }
}
