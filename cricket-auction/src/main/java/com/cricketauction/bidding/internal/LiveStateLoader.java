package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Shared live-state loading, restart recovery, and error builders for lot and bidding services
 * (FEAT-007, FEAT-023, ADR-0022).
 */
@Component
class LiveStateLoader {

    private final AuctionDirectory auctionDirectory;
    private final PlayerLots playerLots;
    private final TeamPurses teamPurses;
    private final LiveAuctionStore store;
    private final LiveSseHub sseHub;
    private final Clock clock;

    LiveStateLoader(
            AuctionDirectory auctionDirectory,
            PlayerLots playerLots,
            TeamPurses teamPurses,
            LiveAuctionStore store,
            LiveSseHub sseHub,
            Clock clock) {
        this.auctionDirectory = auctionDirectory;
        this.playerLots = playerLots;
        this.teamPurses = teamPurses;
        this.store = store;
        this.sseHub = sseHub;
        this.clock = clock;
    }

    AuctionRef requireLiveOwnerAuction(String publicId, long actingUserId) {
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

    AuctionLiveState ensureLiveLoaded(AuctionRef auction) {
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

    AuctionLiveState loadAndRecoverLiveState(AuctionRef auction) {
        BidRules bidRules = auctionDirectory.bidRules(auction.id());
        List<TeamPurseSummary> teams = teamPurses.pursesOf(auction.id());
        PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
        long auctionId = auction.id();
        AuctionLiveState state = new AuctionLiveState(
                auctionId, auction.publicId(), bidRules, teams, counts, () -> sseHub.auctionConnections(auctionId));

        Optional<PlayerLot> inBidding = playerLots.findInBidding(auction.id());
        if (inBidding.isPresent()) {
            PlayerLot player = inBidding.get();
            List<Long> availablePrices = playerLots.availableBasePrices(auction.id());
            InMemoryLot recovered = buildInMemoryLot(bidRules, player, availablePrices, teams);
            state.openLot(recovered);
            LotEventPayload restarted = state.lotEventPayload();
            sseHub.enqueue(auction.id(), "lot-restarted", restarted.seq(), restarted, false);
            FinalLog.event("bidding", "lot.restarted",
                    "auctionId=" + auction.publicId()
                            + " playerId=" + player.id()
                            + " lotId=" + recovered.lotId());
        }
        return state;
    }

    void refreshLiveTeamsAndCountsIfOpen(long auctionId, AuctionLiveState live) {
        if (live.lot() == null || live.lot().state() != LotState.CLOSING) {
            live.updateTeamsAndCounts(
                    teamPurses.pursesOf(auctionId),
                    playerLots.statusCounts(auctionId));
        }
    }

    InMemoryLot buildInMemoryLot(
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

    LiveStateResponse buildDbSnapshot(AuctionRef auction) {
        List<TeamPurseSummary> teams = teamPurses.pursesOf(auction.id());
        PlayerStatusCounts counts = playerLots.statusCounts(auction.id());
        return AuctionLiveState.dbSnapshot(auction.status(), teams, counts, sseHub.auctionConnections(auction.id()));
    }

    Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    ApiException auctionNotLive() {
        return new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_LIVE",
                "This action is only allowed while the auction is LIVE.");
    }

    ApiException conflictWithState(String errorCode, String message, LiveStateResponse state) {
        return new ApiException(HttpStatus.CONFLICT, errorCode, message)
                .withProperty("state", state);
    }
}
