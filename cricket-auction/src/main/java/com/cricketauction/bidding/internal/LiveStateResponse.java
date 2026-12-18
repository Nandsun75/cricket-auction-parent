package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.player.PlayerStatusCounts;
import java.util.List;

/**
 * Live state snapshot returned by lot mutations, {@code GET /live/state} and 409 {@code state} extensions (FEAT-007 BR-6).
 * {@code viewers} is the number of open live streams for the auction on this instance (FEAT-026 BR-1, BR-2).
 */
record LiveStateResponse(
        long seq,
        AuctionStatus auctionStatus,
        LiveLotResponse lot,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts,
        int viewers) {
}
