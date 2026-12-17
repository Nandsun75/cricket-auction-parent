package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.metrics.BusinessMetrics;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import com.cricketauction.team.TeamSummary;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Live bidding and sale settlement service (FEAT-023, ADR-0021, ADR-0022).
 */
@Service
class LiveBiddingService {

    private final AuctionDirectory auctionDirectory;
    private final AuctionGuard auctionGuard;
    private final TeamDirectory teamDirectory;
    private final TeamPurses teamPurses;
    private final PlayerLots playerLots;
    private final BiddingRepository biddingRepository;
    private final LiveAuctionStore store;
    private final LiveStateLoader stateLoader;
    private final LiveSseHub sseHub;
    private final TransactionTemplate tx;
    private final BiddingMetrics metrics;

    private record SaleDbResult(TeamPurse purse, PlayerStatusCounts counts) {
    }

    LiveBiddingService(
            AuctionDirectory auctionDirectory,
            AuctionGuard auctionGuard,
            TeamDirectory teamDirectory,
            TeamPurses teamPurses,
            PlayerLots playerLots,
            BiddingRepository biddingRepository,
            LiveAuctionStore store,
            LiveStateLoader stateLoader,
            LiveSseHub sseHub,
            TransactionTemplate tx,
            BiddingMetrics metrics) {
        this.auctionDirectory = auctionDirectory;
        this.auctionGuard = auctionGuard;
        this.teamDirectory = teamDirectory;
        this.teamPurses = teamPurses;
        this.playerLots = playerLots;
        this.biddingRepository = biddingRepository;
        this.store = store;
        this.stateLoader = stateLoader;
        this.sseHub = sseHub;
        this.tx = tx;
        this.metrics = metrics;
    }

    BidResponse placeBid(String publicId, long actingUserId, LotValidator.ValidBid request) {
        BidResponse response;
        try {
            response = bid(publicId, actingUserId, request);
        } catch (ApiException e) {
            metrics.bid(BusinessMetrics.outcome(e.errorCode()));
            throw e;
        }
        metrics.bid(response.accepted() ? "accepted" : BusinessMetrics.outcome(response.reason()));
        return response;
    }

    private BidResponse bid(String publicId, long actingUserId, LotValidator.ValidBid request) {
        AuctionRef auction = auctionDirectory.find(publicId);
        if (auction.status() != AuctionStatus.LIVE) {
            throw rejectNonLiveBid(auction.id(), publicId, actingUserId);
        }

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = store.get(auction.id());
            if (live == null) {
                AuctionRef fresh = auctionDirectory.findById(auction.id());
                if (fresh.status() != AuctionStatus.LIVE) {
                    throw rejectNonLiveBid(fresh.id(), publicId, actingUserId);
                }
                live = stateLoader.loadAndRecoverLiveState(fresh);
                store.put(fresh.id(), live);
            }

            TeamPurseSummary team = live.teamByOwner(actingUserId);
            if (team == null) {
                FinalLog.event("bidding", "bid.rejected", "auctionId=" + publicId + " reason=NOT_TEAM_OWNER");
                throw notTeamOwner();
            }

            InMemoryLot lot = live.lot();
            if (lot == null || !lot.lotId().equals(request.lotId())) {
                FinalLog.event("bidding", "bid.rejected", "auctionId=" + publicId + " reason=NO_OPEN_LOT");
                throw stateLoader.conflictWithState("NO_OPEN_LOT", "No matching open lot.", live.snapshot());
            }

            if (Long.valueOf(team.teamId()).equals(lot.leadingTeamId())) {
                FinalLog.event("bidding", "bid.ignored",
                        "auctionId=" + publicId + " lotId=" + lot.lotId()
                                + " teamId=" + team.teamId() + " reason=ALREADY_LEADING");
                return BidResponse.alreadyLeading(live.snapshot());
            }

            if (lot.state() == LotState.CLOSING) {
                FinalLog.event("bidding", "bid.rejected",
                        "auctionId=" + publicId + " lotId=" + lot.lotId() + " reason=LOT_CLOSING");
                throw stateLoader.conflictWithState("LOT_CLOSING", "Lot is currently closing.", live.snapshot());
            }

            if (request.version() != lot.version()) {
                FinalLog.event("bidding", "bid.rejected",
                        "auctionId=" + publicId + " lotId=" + lot.lotId() + " reason=BID_OUTDATED");
                throw stateLoader.conflictWithState("BID_OUTDATED", "Lot version does not match.", live.snapshot());
            }

            List<Long> bidOptions = lot.bidOptions(live.bidRules());
            if (!bidOptions.contains(request.amount())) {
                FinalLog.event("bidding", "bid.rejected",
                        "auctionId=" + publicId + " lotId=" + lot.lotId() + " reason=INVALID_BID_AMOUNT");
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BID_AMOUNT",
                        "Bid amount must be one of the current bid options.");
            }

            if (team.squadSize() >= team.maxPlayers()) {
                FinalLog.event("bidding", "bid.rejected",
                        "auctionId=" + publicId + " lotId=" + lot.lotId() + " reason=SQUAD_FULL");
                throw stateLoader.conflictWithState("SQUAD_FULL", "Team squad is already full.", live.snapshot());
            }

            long maxBid = lot.maxBidFor(team.teamId());
            if (request.amount() > maxBid) {
                FinalLog.event("bidding", "bid.rejected",
                        "auctionId=" + publicId + " lotId=" + lot.lotId() + " reason=BID_ABOVE_MAX_BID");
                throw stateLoader.conflictWithState("BID_ABOVE_MAX_BID",
                                "Bid amount exceeds team's maximum allowed bid.", live.snapshot())
                        .withProperty("maxBid", maxBid);
            }

            live.recordBid(team.teamId(), request.amount(), stateLoader.nowMicros());
            BidEventPayload bidEvent = live.bidEventPayload();
            sseHub.enqueue(auction.id(), "bid", bidEvent.seq(), bidEvent, false);
            FinalLog.event("bidding", "bid.accepted",
                    "auctionId=" + publicId + " lotId=" + lot.lotId()
                            + " teamId=" + team.teamId() + " amount=" + request.amount()
                            + " seq=" + lot.bids().size());
            return BidResponse.accepted(live.snapshot());
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }
    }

    SoldResponse markSold(String publicId, long actingUserId, LotValidator.ValidSold request) {
        AuctionRef auction = stateLoader.requireLiveOwnerAuction(publicId, actingUserId);

        String closingLotId;
        long playerId;
        long openingPrice;
        Instant openedAt;
        List<LiveBidResponse> bids;
        long winningTeamId;
        long winningPrice;

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = stateLoader.ensureLiveLoaded(auction);
            SoldResponse cached = live.soldByLotId(request.lotId());
            if (cached != null) {
                return cached;
            }

            InMemoryLot lot = live.lot();
            if (lot == null || !lot.lotId().equals(request.lotId())) {
                Optional<SoldResponse> persisted = recoverSoldFromDb(auction, request.lotId(), live);
                if (persisted.isPresent()) {
                    return persisted.get();
                }
                stateLoader.refreshLiveTeamsAndCountsIfOpen(auction.id(), live);
                throw stateLoader.conflictWithState("NO_OPEN_LOT", "No matching open lot.", live.snapshot());
            }

            if (lot.state() == LotState.CLOSING) {
                throw stateLoader.conflictWithState("LOT_CLOSING", "Lot is currently closing.", live.snapshot());
            }
            if (request.version() != lot.version()) {
                throw stateLoader.conflictWithState("BID_OUTDATED", "Lot version does not match.", live.snapshot());
            }
            if (lot.bids().isEmpty()) {
                throw stateLoader.conflictWithState("NO_BIDS",
                        "Cannot mark lot sold without any bids.", live.snapshot());
            }

            lot.markClosing();
            closingLotId = lot.lotId();
            playerId = lot.player().id();
            openingPrice = lot.openingPrice();
            openedAt = lot.openedAt();
            bids = lot.bids();
            winningTeamId = lot.leadingTeamId();
            winningPrice = lot.currentPrice();
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }

        // Release the per-auction lock across the DB transaction so concurrent bids/solds see LOT_CLOSING immediately.
        Instant soldAt = stateLoader.nowMicros();
        SaleDbResult db;
        try {
            db = FinalLog.timed("db", "sale.commit", () -> tx.execute(status -> {
                auctionGuard.lockForChange(publicId, actingUserId, ChangeScope.LOTS);
                playerLots.recordSale(auction.id(), playerId, winningTeamId, winningPrice, soldAt);
                TeamPurse purse = teamPurses.recordPurchase(auction.id(), winningTeamId, winningPrice);
                biddingRepository.insertLot(auction.id(), playerId, closingLotId, openingPrice, openedAt, soldAt);
                biddingRepository.insertBids(auction.id(), playerId, bids);
                PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
                return new SaleDbResult(purse, counts);
            }));
        } catch (PurseCheckFailedException e) {
            LiveStateResponse state = reopenClosingLot(auction, closingLotId);
            throw stateLoader.conflictWithState(PurseCheckFailedException.ERROR_CODE, e.getMessage(), state);
        } catch (RuntimeException e) {
            reopenClosingLot(auction, closingLotId);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SALE_NOT_SAVED",
                    "Could not save sale; the lot remains open. Please try again.");
        }

        SoldResponse response = new SoldResponse(
                new SaleSummary(playerId, winningTeamId, winningPrice, soldAt, bids.size()),
                db.purse());
        metrics.lotSold(winningPrice, bids.size());

        lock.lock();
        try {
            AuctionLiveState live = store.get(auction.id());
            if (live != null) {
                live.recordSale(closingLotId, winningTeamId, db.purse(), db.counts(), response);
                SoldEventPayload soldEvent = live.soldEventPayload(response);
                sseHub.enqueue(auction.id(), "sold", soldEvent.seq(), soldEvent, false);
            } else {
                List<LiveTeamResponse> teams = AuctionLiveState.toNoLotTeams(teamPurses.pursesOf(auction.id()));
                SoldEventPayload soldEvent = new SoldEventPayload(
                        1L, response.sale(), response.purse(), teams, db.counts());
                sseHub.enqueue(auction.id(), "sold", soldEvent.seq(), soldEvent, false);
            }
            FinalLog.event("bidding", "lot.sold",
                    "auctionId=" + publicId + " playerId=" + playerId
                            + " teamId=" + winningTeamId + " price=" + winningPrice + " lotId=" + closingLotId);
            return response;
        } finally {
            lock.unlock();
            sseHub.drain(auction.id());
        }
    }

    @EventListener
    void onAuctionDeleting(AuctionDeleting event) {
        biddingRepository.deleteByAuctionId(event.auctionId());
    }

    private Optional<SoldResponse> recoverSoldFromDb(AuctionRef auction, String lotId, AuctionLiveState live) {
        return biddingRepository.findSaleByLotId(auction.id(), lotId).map(sale -> {
            TeamPurseSummary buyer = teamPurses.pursesOf(auction.id()).stream()
                    .filter(t -> t.teamId() == sale.teamId())
                    .findFirst()
                    .orElseThrow();
            long spent = auction.budgetPerTeam() - buyer.remaining();
            TeamPurse purse = TeamPurse.of(
                    auction.budgetPerTeam(), spent, buyer.squadSize(), buyer.maxPlayers());
            SoldResponse recovered = new SoldResponse(sale, purse);
            live.recordSold(lotId, recovered);
            return recovered;
        });
    }

    private LiveStateResponse reopenClosingLot(AuctionRef auction, String closingLotId) {
        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            AuctionLiveState live = store.get(auction.id());
            if (live != null && live.lot() != null
                    && live.lot().lotId().equals(closingLotId)
                    && live.lot().state() == LotState.CLOSING) {
                live.lot().reopen();
            }
            return live != null ? live.snapshot() : stateLoader.buildDbSnapshot(auction);
        } finally {
            lock.unlock();
        }
    }

    private ApiException rejectNonLiveBid(long auctionId, String publicId, long actingUserId) {
        Optional<TeamSummary> team = teamDirectory.findByAuctionAndOwner(auctionId, actingUserId);
        if (team.isEmpty() || team.get().ownerStatus() != OwnerStatus.ACCEPTED) {
            FinalLog.event("bidding", "bid.rejected", "auctionId=" + publicId + " reason=NOT_TEAM_OWNER");
            return notTeamOwner();
        }
        FinalLog.event("bidding", "bid.rejected", "auctionId=" + publicId + " reason=AUCTION_NOT_LIVE");
        return stateLoader.auctionNotLive();
    }

    private static ApiException notTeamOwner() {
        return new ApiException(HttpStatus.FORBIDDEN, "NOT_TEAM_OWNER",
                "Only an accepted team owner in this auction can place a bid.");
    }
}
