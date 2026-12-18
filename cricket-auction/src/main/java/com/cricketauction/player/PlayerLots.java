package com.cricketauction.player;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Public lot-lifecycle SPI of the {@code player} module for {@code bidding} (FEAT-004 BR-11a, ADR-0021, ADR-0022).
 */
public interface PlayerLots {

    Optional<PlayerLot> putUp(long auctionId);

    /**
     * Puts up the chosen player: AVAILABLE -> IN_BIDDING in one guarded update ({@code status = 'AVAILABLE'}),
     * so two quick requests cannot open two lots (FEAT-024 BR-2, BR-4). Must run inside the caller's transaction.
     */
    ChosenPutUp putUp(long auctionId, long playerId);

    List<Long> availableBasePrices(long auctionId);

    PlayerStatusCounts statusCounts(long auctionId);

    Optional<PlayerLot> findById(long auctionId, long playerId);

    Optional<PlayerLot> findInBidding(long auctionId);

    void recordSale(long auctionId, long playerId, long teamId, long price, Instant soldAt);

    void markUnsold(long auctionId, long playerId);
}
