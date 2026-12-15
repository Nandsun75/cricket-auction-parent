package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Live lot lifecycle service: put up, unsold, live state read and restart recovery (FEAT-007, ADR-0021, ADR-0022).
 */
@Service
class LiveLotService {

    private final AuctionDirectory auctionDirectory;
    private final AuctionGuard auctionGuard;
    private final PlayerLots playerLots;
    private final TeamPurses teamPurses;
    private final LiveAuctionStore store;
    private final TransactionTemplate tx;
    private final Clock clock;

    private record PutUpDbResult(
            Optional<PlayerLot> player,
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
            TransactionTemplate tx,
            Clock clock) {
        this.auctionDirectory = auctionDirectory;
        this.auctionGuard = auctionGuard;
        this.playerLots = playerLots;
        this.teamPurses = teamPurses;
        this.store = store;
        this.tx = tx;
        this.clock = clock;
    }

    LiveStateResponse putUp(String publicId, long actingUserId) {
        AuctionRef auction = requireLiveOwnerAuction(publicId, actingUserId);

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = ensureLiveLoaded(auction);
            if (live.lot() != null) {
                if (live.lot().state() != LotState.CLOSING) {
                    live.updateTeamsAndCounts(
                            teamPurses.pursesOf(auction.id()),
                            playerLots.statusCounts(auction.id()));
                }
                throw conflictWithState("LOT_ALREADY_OPEN",
                        "A lot is already open for this auction.", live.snapshot());
            }

            PutUpDbResult db = tx.execute(status -> {
                auctionGuard.lockForChange(publicId, actingUserId, ChangeScope.LOTS);
                Optional<PlayerLot> maybePlayer = playerLots.putUp(auction.id());
                List<Long> prices = maybePlayer.isPresent()
                        ? playerLots.availableBasePrices(auction.id())
                        : List.of();
                PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
                List<TeamPurseSummary> teams = teamPurses.pursesOf(auction.id());
                return new PutUpDbResult(maybePlayer, prices, counts, teams);
            });

            live.updateTeamsAndCounts(db.teams(), db.counts());
            if (db.player().isEmpty()) {
                throw conflictWithState("NO_PLAYER_AVAILABLE",
                        "No available player to put up.", live.snapshot());
            }

            PlayerLot player = db.player().get();
            InMemoryLot opened = buildInMemoryLot(live.bidRules(), player, db.availableBasePrices(), db.teams());
            live.openLot(opened);
            FinalLog.event("bidding", "lot.opened",
                    "auctionId=" + publicId + " playerId=" + player.id() + " lotId=" + opened.lotId());
            return live.snapshot();
        } finally {
            lock.unlock();
        }
    }

    LiveStateResponse markUnsold(String publicId, long actingUserId, LotValidator.ValidUnsold request) {
        AuctionRef auction = requireLiveOwnerAuction(publicId, actingUserId);

        String closingLotId;
        long playerId;
        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = ensureLiveLoaded(auction);
            InMemoryLot lot = live.lot();
            if (lot == null || !lot.lotId().equals(request.lotId())) {
                if (lot == null || lot.state() != LotState.CLOSING) {
                    live.updateTeamsAndCounts(
                            teamPurses.pursesOf(auction.id()),
                            playerLots.statusCounts(auction.id()));
                }
                throw conflictWithState("NO_OPEN_LOT", "No matching open lot.", live.snapshot());
            }
            if (lot.state() == LotState.CLOSING) {
                throw conflictWithState("LOT_CLOSING", "Lot is currently closing.", live.snapshot());
            }
            if (!lot.bids().isEmpty()) {
                throw conflictWithState("LOT_HAS_BIDS",
                        "Cannot mark lot unsold after bids have been placed.", live.snapshot());
            }
            if (request.version() != lot.version()) {
                throw conflictWithState("BID_OUTDATED", "Lot version does not match.", live.snapshot());
            }
            lot.markClosing();
            closingLotId = lot.lotId();
            playerId = lot.player().id();
        } finally {
            lock.unlock();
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
                return AuctionLiveState.dbSnapshot(AuctionStatus.LIVE, db.teams(), db.counts());
            }
            live.closeLot(db.teams(), db.counts());
            FinalLog.event("bidding", "lot.unsold",
                    "auctionId=" + publicId + " playerId=" + playerId + " lotId=" + closingLotId);
            return live.snapshot();
        } finally {
            lock.unlock();
        }
    }

    LiveStateResponse getLiveState(String publicId) {
        AuctionRef auction = auctionDirectory.find(publicId);
        if (auction.status() != AuctionStatus.LIVE) {
            return buildDbSnapshot(auction);
        }

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = store.get(auction.id());
            if (live == null) {
                AuctionRef fresh = auctionDirectory.findById(auction.id());
                if (fresh.status() != AuctionStatus.LIVE) {
                    return buildDbSnapshot(fresh);
                }
                live = loadAndRecoverLiveState(fresh);
                store.put(fresh.id(), live);
                return live.snapshot();
            }
            if (live.lot() == null || live.lot().state() != LotState.CLOSING) {
                live.updateTeamsAndCounts(
                        teamPurses.pursesOf(auction.id()),
                        playerLots.statusCounts(auction.id()));
            }
            return live.snapshot();
        } finally {
            lock.unlock();
        }
    }

    private AuctionRef requireLiveOwnerAuction(String publicId, long actingUserId) {
        AuctionRef auction = auctionDirectory.find(publicId);
        if (auction.ownerUserId() != actingUserId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_AUCTION_OWNER",
                    "Only the auction owner can perform this action.");
        }
        if (auction.status() != AuctionStatus.LIVE) {
            throw auctionNotLive();
        }
        return auction;
    }

    private AuctionLiveState ensureLiveLoaded(AuctionRef auction) {
        AuctionLiveState existing = store.get(auction.id());
        if (existing != null) {
            return existing;
        }
        AuctionRef fresh = auctionDirectory.findById(auction.id());
        if (fresh.status() != AuctionStatus.LIVE) {
            throw auctionNotLive();
        }
        AuctionLiveState loaded = loadAndRecoverLiveState(fresh);
        store.put(fresh.id(), loaded);
        return loaded;
    }

    private AuctionLiveState loadAndRecoverLiveState(AuctionRef auction) {
        BidRules bidRules = auctionDirectory.bidRules(auction.id());
        List<TeamPurseSummary> teams = teamPurses.pursesOf(auction.id());
        PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
        AuctionLiveState state = new AuctionLiveState(auction.id(), auction.publicId(), bidRules, teams, counts);

        Optional<PlayerLot> inBidding = playerLots.findInBidding(auction.id());
        if (inBidding.isPresent()) {
            PlayerLot player = inBidding.get();
            List<Long> availablePrices = playerLots.availableBasePrices(auction.id());
            InMemoryLot recovered = buildInMemoryLot(bidRules, player, availablePrices, teams);
            state.openLot(recovered);
            FinalLog.event("bidding", "lot.restarted",
                    "auctionId=" + auction.publicId()
                            + " playerId=" + player.id()
                            + " lotId=" + recovered.lotId());
        }
        return state;
    }

    private InMemoryLot buildInMemoryLot(
            BidRules bidRules,
            PlayerLot player,
            List<Long> availableBasePrices,
            List<TeamPurseSummary> teams) {
        long openingPrice = bidRules.openingBid(player.basePrice());
        long[] pool = availableBasePrices.stream()
                .mapToLong(bidRules::openingBid)
                .sorted()
                .toArray();
        Map<Long, Long> maxBidByTeamId = new LinkedHashMap<>();
        for (TeamPurseSummary team : teams) {
            maxBidByTeamId.put(team.teamId(), bidRules.maxBid(team.remaining(), team.squadSize(), pool));
        }
        return new InMemoryLot(
                UUID.randomUUID().toString(),
                player,
                openingPrice,
                nowMicros(),
                maxBidByTeamId);
    }

    private LiveStateResponse buildDbSnapshot(AuctionRef auction) {
        List<TeamPurseSummary> teams = teamPurses.pursesOf(auction.id());
        PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
        return AuctionLiveState.dbSnapshot(auction.status(), teams, counts);
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ApiException auctionNotLive() {
        return new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_LIVE",
                "This action is only allowed while the auction is LIVE.");
    }

    private static ApiException conflictWithState(String errorCode, String message, LiveStateResponse state) {
        return new ApiException(HttpStatus.CONFLICT, errorCode, message)
                .withProperty("state", state);
    }
}
