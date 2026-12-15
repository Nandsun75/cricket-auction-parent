package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.player.PlayerStatusCounts;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Response of {@code POST /api/v1/auctions/{id}/lots/current/bids} merging {@code accepted}
 * (and optional {@code reason}) with all top-level live state fields (FEAT-023 BR-3, BR-4).
 */
record BidResponse(
        boolean accepted,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
        long seq,
        AuctionStatus auctionStatus,
        LiveLotResponse lot,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts) {

    static BidResponse accepted(LiveStateResponse state) {
        return new BidResponse(true, null, state.seq(), state.auctionStatus(),
                state.lot(), state.teams(), state.counts());
    }

    static BidResponse alreadyLeading(LiveStateResponse state) {
        return new BidResponse(false, "ALREADY_LEADING", state.seq(), state.auctionStatus(),
                state.lot(), state.teams(), state.counts());
    }
}
