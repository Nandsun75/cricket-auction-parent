package com.cricketauction.player.internal;

import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.ChosenPutUp;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerStatusCounts;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link PlayerLots} implementation for {@code bidding} (FEAT-004 BR-11a). */
@Service
class DefaultPlayerLots implements PlayerLots {

    private final PlayerRepository repository;
    private final Clock clock;

    DefaultPlayerLots(PlayerRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Optional<PlayerLot> putUp(long auctionId) {
        try {
            return repository.putUpRandom(auctionId, nowMicros()).map(PlayerRow::toLot);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "LOT_ALREADY_OPEN",
                    "Another player is already in bidding for this auction.");
        }
    }

    @Override
    @Transactional
    public ChosenPutUp putUp(long auctionId, long playerId) {
        if (playerId <= 0) {
            return new ChosenPutUp.NotFound();
        }
        Optional<PlayerRow> putUp;
        try {
            putUp = repository.putUpChosen(auctionId, playerId, nowMicros());
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "LOT_ALREADY_OPEN",
                    "Another player is already in bidding for this auction.");
        }
        if (putUp.isPresent()) {
            return new ChosenPutUp.PutUp(putUp.get().toLot());
        }
        return repository.findByAuctionAndId(auctionId, playerId)
                .<ChosenPutUp>map(row -> new ChosenPutUp.NotAvailable(row.status()))
                .orElseGet(ChosenPutUp.NotFound::new);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Long> availableBasePrices(long auctionId) {
        return repository.findAvailableBasePrices(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public PlayerStatusCounts statusCounts(long auctionId) {
        return repository.statusCounts(auctionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PlayerLot> findById(long auctionId, long playerId) {
        return repository.findByAuctionAndId(auctionId, playerId).map(PlayerRow::toLot);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PlayerLot> findInBidding(long auctionId) {
        return repository.findInBidding(auctionId).map(PlayerRow::toLot);
    }

    @Override
    @Transactional
    public void recordSale(long auctionId, long playerId, long teamId, long price, Instant soldAt) {
        Instant truncatedSoldAt = soldAt.truncatedTo(ChronoUnit.MICROS);
        int rows = repository.recordSale(auctionId, playerId, teamId, price, truncatedSoldAt, nowMicros());
        if (rows == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_NOT_IN_BIDDING",
                    "Player is not currently in bidding.");
        }
    }

    @Override
    @Transactional
    public void markUnsold(long auctionId, long playerId) {
        int rows = repository.markUnsold(auctionId, playerId, nowMicros());
        if (rows == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_NOT_IN_BIDDING",
                    "Player is not currently in bidding.");
        }
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
