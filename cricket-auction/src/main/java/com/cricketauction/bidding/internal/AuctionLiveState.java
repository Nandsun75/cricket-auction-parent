package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurseSummary;
import java.util.List;

/**
 * Per-auction in-memory live state (FEAT-007, ADR-0022).
 * Only accessed while holding the auction's lock in {@link LiveAuctionStore}.
 */
final class AuctionLiveState {

    private final long auctionId;
    private final String publicId;
    private final BidRules bidRules;

    private long seq;
    private InMemoryLot lot;
    private List<TeamPurseSummary> teams;
    private PlayerStatusCounts counts;

    AuctionLiveState(
            long auctionId,
            String publicId,
            BidRules bidRules,
            List<TeamPurseSummary> teams,
            PlayerStatusCounts counts) {
        this.auctionId = auctionId;
        this.publicId = publicId;
        this.bidRules = bidRules;
        this.teams = List.copyOf(teams);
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

    void openLot(InMemoryLot newLot) {
        this.lot = newLot;
        this.seq++;
    }

    void closeLot(List<TeamPurseSummary> teams, PlayerStatusCounts counts) {
        this.lot = null;
        this.teams = List.copyOf(teams);
        this.counts = counts;
        this.seq++;
    }

    void updateTeamsAndCounts(List<TeamPurseSummary> teams, PlayerStatusCounts counts) {
        this.teams = List.copyOf(teams);
        this.counts = counts;
    }

    LiveStateResponse snapshot() {
        if (lot == null) {
            return new LiveStateResponse(seq, AuctionStatus.LIVE, null, toNoLotTeams(teams), counts);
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
        return new LiveStateResponse(seq, AuctionStatus.LIVE, lotResponse, teamResponses, counts);
    }

    static LiveStateResponse dbSnapshot(
            AuctionStatus status,
            List<TeamPurseSummary> teams,
            PlayerStatusCounts counts) {
        return new LiveStateResponse(0L, status, null, toNoLotTeams(teams), counts);
    }

    private static List<LiveTeamResponse> toNoLotTeams(List<TeamPurseSummary> teams) {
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
