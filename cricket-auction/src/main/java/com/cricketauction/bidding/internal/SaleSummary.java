package com.cricketauction.bidding.internal;

import java.time.Instant;

/** Sale details inside {@link SoldResponse} (FEAT-023 BR-7). */
record SaleSummary(
        long playerId,
        long teamId,
        long price,
        Instant soldAt,
        int bidCount) {
}
