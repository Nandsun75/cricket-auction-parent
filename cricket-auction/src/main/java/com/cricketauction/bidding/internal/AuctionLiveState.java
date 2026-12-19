package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;

/**
 * Per-auction in-memory live state (FEAT-007, FEAT-023, ADR-0022).
 * Only accessed while holding the auction's lock in {@link LiveAuctionStore}.
 */
final class AuctionLiveState {

    private final long auctionId;
    private final String publicId;
    private final BidRules bidRules;
    private final IntSupplier viewers;
    private final Map<String, SoldResponse> soldByLotId = new HashMap<>();

    private long seq;
    private InMemoryLot lot;
    private List<TeamPurseSummary> teams;
    private Map<Long, TeamPurseSummary> teamsByOwnerUserId;
    private Map<Long, TeamPurseSummary> teamsById;
    private PlayerStatusCounts counts;

    AuctionLiveState(
            long auctionId,
            String publicId,
            BidRules bidRules,
            List<TeamPurseSummary> teams,
            PlayerStatusCounts counts,
            IntSupplier viewers) {
        this.auctionId = auctionId;
        this.publicId = publicId;
        this.bidRules = bidRules;
        this.viewers = viewers;
        setTeams(teams);
        this.counts = counts;
    }

    long auctionId() {
        return auctionId;
    }

    BidRules bidRules() {
        return bidRules;
    }

    InMemoryLot lot() {
        return lot;
    }

    TeamPurseSummary teamByOwner(long ownerUserId) {
        return teamsByOwnerUserId.get(ownerUserId);
    }

    TeamPurseSummary teamById(long teamId) {
        return teamsById.get(teamId);
    }

    SoldResponse soldByLotId(String lotId) {
        return soldByLotId.get(lotId);
    }

    void recordSold(String lotId, SoldResponse soldResponse) {
        soldByLotId.put(lotId, soldResponse);
    }

    void openLot(InMemoryLot newLot) {
        this.lot = newLot;
        this.seq++;
    }

    void recordBid(long teamId, long amount, Instant at) {
        this.lot.recordBid(teamId, amount, at);
        this.seq++;
    }

    void closeLot(List<TeamPurseSummary> teams, PlayerStatusCounts counts) {
        this.lot = null;
        setTeams(teams);
        this.counts = counts;
        this.seq++;
    }

    void recordSale(
            String lotId,
            long buyerTeamId,
            TeamPurse buyerPurse,
            PlayerStatusCounts counts,
            SoldResponse soldResponse) {
        this.lot = null;
        List<TeamPurseSummary> updatedTeams = this.teams.stream()
                .map(t -> t.teamId() == buyerTeamId
                        ? new TeamPurseSummary(
                                t.teamId(),
                                t.name(),
                                t.logoUrl(),
                                t.ownerUserId(),
                                buyerPurse.remaining(),
                                buyerPurse.squadSize(),
                                buyerPurse.maxPlayers())
                        : t)
                .toList();
        setTeams(updatedTeams);
        this.counts = counts;
        this.soldByLotId.put(lotId, soldResponse);
        this.seq++;
    }

    void updateTeamsAndCounts(List<TeamPurseSummary> teams, PlayerStatusCounts counts) {
        setTeams(teams);
        this.counts = counts;
    }

    long nextSeq() {
        return ++this.seq;
    }

    PlayerAvailableEventPayload recordPlayerAvailable(long playerId, PlayerStatusCounts counts) {
        this.counts = counts;
        this.seq++;
        return new PlayerAvailableEventPayload(seq, playerId, counts);
    }

    LotEventPayload lotEventPayload() {
        LiveStateResponse snap = snapshot();
        return new LotEventPayload(snap.seq(), snap.lot(), snap.teams(), snap.counts());
    }

    BidEventPayload bidEventPayload() {
        LiveStateResponse snap = snapshot();
        LiveBidResponse latestBid = snap.lot().bids().getLast();
        return new BidEventPayload(snap.seq(), latestBid, snap.lot(), snap.teams(), snap.counts());
    }

    SoldEventPayload soldEventPayload(SoldResponse soldResponse) {
        LiveStateResponse snap = snapshot();
        return new SoldEventPayload(snap.seq(), soldResponse.sale(), soldResponse.purse(), snap.teams(), snap.counts());
    }

    UnsoldEventPayload unsoldEventPayload(long playerId) {
        LiveStateResponse snap = snapshot();
        return new UnsoldEventPayload(snap.seq(), playerId, snap.teams(), snap.counts());
    }

    LiveStateResponse snapshot() {
        if (lot == null) {
            return new LiveStateResponse(seq, AuctionStatus.LIVE, null, toNoLotTeams(teams), counts, viewers.getAsInt());
        }
        LiveLotResponse lotResponse = lot.toResponse(publicId, bidRules);
        long minOption = lotResponse.bidOptions().getFirst();
        List<LiveTeamResponse> teamResponses = teams.stream()
                .map(t -> {
                    long maxBid = lot.maxBidFor(t.teamId());
                    boolean canBid = t.squadSize() < t.maxPlayers() && maxBid >= minOption;
                    return new LiveTeamResponse(
                            t.teamId(),
                            t.name(),
                            t.logoUrl(),
                            t.remaining(),
                            t.squadSize(),
                            t.maxPlayers(),
                            maxBid,
                            canBid);
                })
                .toList();
        return new LiveStateResponse(seq, AuctionStatus.LIVE, lotResponse, teamResponses, counts, viewers.getAsInt());
    }

    static LiveStateResponse dbSnapshot(
            AuctionStatus status,
            List<TeamPurseSummary> teams,
            PlayerStatusCounts counts,
            int viewers) {
        return new LiveStateResponse(0L, status, null, toNoLotTeams(teams), counts, viewers);
    }

    private void setTeams(List<TeamPurseSummary> teams) {
        this.teams = List.copyOf(teams);
        this.teamsByOwnerUserId = this.teams.stream()
                .collect(Collectors.toUnmodifiableMap(
                        TeamPurseSummary::ownerUserId, Function.identity(), (first, second) -> first));
        this.teamsById = this.teams.stream()
                .collect(Collectors.toUnmodifiableMap(
                        TeamPurseSummary::teamId, Function.identity(), (first, second) -> first));
    }

    static List<LiveTeamResponse> toNoLotTeams(List<TeamPurseSummary> teams) {
        return teams.stream()
                .map(t -> new LiveTeamResponse(
                        t.teamId(),
                        t.name(),
                        t.logoUrl(),
                        t.remaining(),
                        t.squadSize(),
                        t.maxPlayers(),
                        null,
                        null))
                .toList();
    }
}
