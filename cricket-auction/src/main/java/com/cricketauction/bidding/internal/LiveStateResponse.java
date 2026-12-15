package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.player.PlayerStatusCounts;
import java.util.List;

/** Live state snapshot returned by lot mutations, {@code GET /live/state} and 409 {@code state} extensions (FEAT-007 BR-6). */
record LiveStateResponse(
        long seq,
        AuctionStatus auctionStatus,
        LiveLotResponse lot,
        List<LiveTeamResponse> teams,
        PlayerStatusCounts counts) {
}
