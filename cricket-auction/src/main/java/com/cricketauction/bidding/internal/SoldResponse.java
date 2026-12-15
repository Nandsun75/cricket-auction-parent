package com.cricketauction.bidding.internal;

import com.cricketauction.team.TeamPurse;

/** Response of {@code POST /api/v1/auctions/{id}/lots/current/sold} (FEAT-023 BR-7). */
record SoldResponse(
        SaleSummary sale,
        TeamPurse purse) {
}
