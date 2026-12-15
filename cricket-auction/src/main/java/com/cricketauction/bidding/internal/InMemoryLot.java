package com.cricketauction.bidding.internal;

import com.cricketauction.auction.BidRules;
import com.cricketauction.player.PlayerLot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Mutable in-memory state of the currently open lot (FEAT-007, ADR-0022).
 * Only accessed while holding the owning auction's lock in {@link LiveAuctionStore}.
 */
final class InMemoryLot {

    private final String lotId;
    private final PlayerLot player;
    private final long openingPrice;
    private final Instant openedAt;
    private final Map<Long, Long> maxBidByTeamId;
    private final List<LiveBidResponse> bids = new ArrayList<>();

    private Long currentPrice;
    private Long leadingTeamId;
    private long version;
    private LotState state = LotState.OPEN;

    InMemoryLot(
            String lotId,
            PlayerLot player,
            long openingPrice,
            Instant openedAt,
            Map<Long, Long> maxBidByTeamId) {
        this.lotId = lotId;
        this.player = player;
        this.openingPrice = openingPrice;
        this.openedAt = openedAt;
        this.maxBidByTeamId = Map.copyOf(maxBidByTeamId);
    }

    String lotId() {
        return lotId;
    }

    PlayerLot player() {
        return player;
    }

    long openingPrice() {
        return openingPrice;
    }

    Instant openedAt() {
        return openedAt;
    }

    Long currentPrice() {
        return currentPrice;
    }

    Long leadingTeamId() {
        return leadingTeamId;
    }

    long version() {
        return version;
    }

    LotState state() {
        return state;
    }

    List<LiveBidResponse> bids() {
        return List.copyOf(bids);
    }

    List<Long> bidOptions(BidRules rules) {
        return rules.bidOptions(currentPrice, openingPrice);
    }

    long maxBidFor(long teamId) {
        return maxBidByTeamId.getOrDefault(teamId, 0L);
    }

    void markClosing() {
        this.state = LotState.CLOSING;
    }

    void reopen() {
        this.state = LotState.OPEN;
    }

    void recordBid(long teamId, long amount, Instant at) {
        this.version++;
        this.currentPrice = amount;
        this.leadingTeamId = teamId;
        this.bids.add(new LiveBidResponse(bids.size() + 1L, teamId, amount, at));
    }

    LiveLotResponse toResponse(String auctionPublicId, BidRules rules) {
        long effectivePrice = currentPrice != null ? currentPrice : openingPrice;
        List<Long> bidOptions = rules.bidOptions(currentPrice, openingPrice);
        long currentRaise = rules.currentRaise(effectivePrice);
        String photoUrl = player.hasPhoto()
                ? "/api/v1/auctions/" + auctionPublicId + "/players/" + player.id() + "/photo"
                : null;
        LivePlayerResponse livePlayer = new LivePlayerResponse(
                player.id(),
                player.firstName(),
                player.lastName(),
                player.role(),
                photoUrl,
                player.basePrice());
        return new LiveLotResponse(
                lotId,
                livePlayer,
                openingPrice,
                currentPrice,
                leadingTeamId,
                version,
                state,
                openedAt,
                List.copyOf(bids),
                bidOptions,
                currentRaise);
    }
}
