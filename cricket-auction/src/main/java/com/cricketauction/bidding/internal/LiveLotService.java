package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.ChosenPutUp;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Live lot lifecycle service: put up (random or chosen, FEAT-024), unsold and live state read
 * (FEAT-007, ADR-0021, ADR-0022).
 */
@Service
class LiveLotService {

    private final AuctionDirectory auctionDirectory;
    private final AuctionGuard auctionGuard;
    private final PlayerLots playerLots;
    private final TeamPurses teamPurses;
    private final LiveAuctionStore store;
    private final LiveStateLoader stateLoader;
    private final LiveSseHub sseHub;
    private final TransactionTemplate tx;
    private final BiddingMetrics metrics;

    private record PutUpDbResult(
            Optional<PlayerLot> player,
            ChosenPutUp chosen,
            List<Long> availableBasePrices,
            PlayerStatusCounts counts,
            List<TeamPurseSummary> teams) {
    }

    private record UnsoldDbResult(PlayerStatusCounts counts, List<TeamPurseSummary> teams) {
    }

    LiveLotService(
            AuctionDirectory auctionDirectory,
            AuctionGuard auctionGuard,
            PlayerLots playerLots,
            TeamPurses teamPurses,
            LiveAuctionStore store,
            LiveStateLoader stateLoader,
            LiveSseHub sseHub,
            TransactionTemplate tx,
            BiddingMetrics metrics) {
        this.auctionDirectory = auctionDirectory;
        this.auctionGuard = auctionGuard;
        this.playerLots = playerLots;
        this.teamPurses = teamPurses;
        this.store = store;
        this.stateLoader = stateLoader;
        this.sseHub = sseHub;
        this.tx = tx;
        this.metrics = metrics;
    }

    LiveStateResponse putUp(String publicId, long actingUserId) {
        return putUp(publicId, actingUserId, null);
    }

    /**
     * Puts up {@code chosenPlayerId}, or a random AVAILABLE player when it is {@code null} (FEAT-024 BR-1).
     * Owner, LIVE, per-auction lock and LOT_ALREADY_OPEN are checked first (BR-3); then 404 {@code PLAYER_NOT_FOUND}
     * or 409 {@code PLAYER_NOT_AVAILABLE} with the live state (BR-2).
     */
    LiveStateResponse putUp(String publicId, long actingUserId, Long chosenPlayerId) {
        AuctionRef auction = stateLoader.requireLiveOwnerAuction(publicId, actingUserId);

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = stateLoader.ensureLiveLoaded(auction);
            if (live.lot() != null) {
                stateLoader.refreshLiveTeamsAndCountsIfOpen(auction.id(), live);
                throw stateLoader.conflictWithState("LOT_ALREADY_OPEN",
                        "A lot is already open for this auction.", live.snapshot());
            }

            PutUpDbResult db = tx.execute(status -> {
                auctionGuard.lockForChange(publicId, actingUserId, ChangeScope.LOTS);
                ChosenPutUp chosen = chosenPlayerId == null
                        ? null
                        : playerLots.putUp(auction.id(), chosenPlayerId);
                Optional<PlayerLot> maybePlayer = chosenPlayerId == null
                        ? playerLots.putUp(auction.id())
                        : chosen instanceof ChosenPutUp.PutUp put ? Optional.of(put.player()) : Optional.empty();
                List<Long> prices = maybePlayer.isPresent()
                        ? playerLots.availableBasePrices(auction.id())
                        : List.of();
                PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
                List<TeamPurseSummary> teams = teamPurses.pursesOf(auction.id());
                return new PutUpDbResult(maybePlayer, chosen, prices, counts, teams);
            });

            live.updateTeamsAndCounts(db.teams(), db.counts());
            if (db.chosen() instanceof ChosenPutUp.NotFound) {
                throw new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found.");
            }
            if (db.chosen() instanceof ChosenPutUp.NotAvailable) {
                throw stateLoader.conflictWithState("PLAYER_NOT_AVAILABLE",
                        "The chosen player is not available to put up.", live.snapshot());
            }
            if (db.player().isEmpty()) {
                throw stateLoader.conflictWithState("NO_PLAYER_AVAILABLE",
                        "No available player to put up.", live.snapshot());
            }

            PlayerLot player = db.player().get();
            InMemoryLot opened = stateLoader.buildInMemoryLot(
                    live.bidRules(), player, db.availableBasePrices(), db.teams());
            live.openLot(opened);
            LotEventPayload openedEvent = live.lotEventPayload();
            sseHub.enqueue(auction.id(), "lot-opened", openedEvent.seq(), openedEvent, false);
            metrics.lotOpened();
            FinalLog.event("bidding", "lot.opened",
                    "auctionId=" + publicId + " playerId=" + player.id() + " lotId=" + opened.lotId()
                            + " pick=" + (chosenPlayerId == null ? "RANDOM" : "CHOSEN"));
            return live.snapshot();
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }
    }

    LiveStateResponse markUnsold(String publicId, long actingUserId, LotValidator.ValidUnsold request) {
        AuctionRef auction = stateLoader.requireLiveOwnerAuction(publicId, actingUserId);

        String closingLotId;
        long playerId;
        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = stateLoader.ensureLiveLoaded(auction);
            InMemoryLot lot = live.lot();
            if (lot == null || !lot.lotId().equals(request.lotId())) {
                stateLoader.refreshLiveTeamsAndCountsIfOpen(auction.id(), live);
                throw stateLoader.conflictWithState("NO_OPEN_LOT", "No matching open lot.", live.snapshot());
            }
            if (lot.state() == LotState.CLOSING) {
                throw stateLoader.conflictWithState("LOT_CLOSING", "Lot is currently closing.", live.snapshot());
            }
            if (!lot.bids().isEmpty()) {
                throw stateLoader.conflictWithState("LOT_HAS_BIDS",
                        "Cannot mark lot unsold after bids have been placed.", live.snapshot());
            }
            if (request.version() != lot.version()) {
                throw stateLoader.conflictWithState("BID_OUTDATED", "Lot version does not match.", live.snapshot());
            }
            lot.markClosing();
            closingLotId = lot.lotId();
            playerId = lot.player().id();
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }

        // Release the per-auction lock across the DB transaction so concurrent bids/unsolds see LOT_CLOSING immediately.
        UnsoldDbResult db;
        try {
            db = tx.execute(status -> {
                auctionGuard.lockForChange(publicId, actingUserId, ChangeScope.LOTS);
                playerLots.markUnsold(auction.id(), playerId);
                return new UnsoldDbResult(
                        playerLots.statusCounts(auction.id()),
                        teamPurses.pursesOf(auction.id()));
            });
        } catch (RuntimeException e) {
            lock.lock();
            try {
                AuctionLiveState live = store.get(auction.id());
                if (live != null && live.lot() != null
                        && live.lot().lotId().equals(closingLotId)
                        && live.lot().state() == LotState.CLOSING) {
                    live.lot().reopen();
                }
            } finally {
                lock.unlock();
            }
            throw e;
        }

        lock.lock();
        try {
            AuctionLiveState live = store.get(auction.id());
            if (live == null) {
                UnsoldEventPayload payload = new UnsoldEventPayload(
                        1L, playerId, AuctionLiveState.toNoLotTeams(db.teams()), db.counts());
                sseHub.enqueue(auction.id(), "unsold", payload.seq(), payload, false);
                metrics.lotUnsold();
                return AuctionLiveState.dbSnapshot(
                        AuctionStatus.LIVE, db.teams(), db.counts(), sseHub.auctionConnections(auction.id()));
            }
            live.closeLot(db.teams(), db.counts());
            UnsoldEventPayload payload = live.unsoldEventPayload(playerId);
            sseHub.enqueue(auction.id(), "unsold", payload.seq(), payload, false);
            metrics.lotUnsold();
            FinalLog.event("bidding", "lot.unsold",
                    "auctionId=" + publicId + " playerId=" + playerId + " lotId=" + closingLotId);
            return live.snapshot();
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }
    }

    LiveStateResponse getLiveState(String publicId) {
        AuctionRef auction = auctionDirectory.find(publicId);
        if (auction.status() != AuctionStatus.LIVE) {
            return stateLoader.buildDbSnapshot(auction);
        }

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = store.get(auction.id());
            if (live == null) {
                AuctionRef fresh = auctionDirectory.findById(auction.id());
                if (fresh.status() != AuctionStatus.LIVE) {
                    return stateLoader.buildDbSnapshot(fresh);
                }
                live = stateLoader.loadAndRecoverLiveState(fresh);
                store.put(fresh.id(), live);
                return live.snapshot();
            }
            stateLoader.refreshLiveTeamsAndCountsIfOpen(auction.id(), live);
            return live.snapshot();
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }
    }
}
