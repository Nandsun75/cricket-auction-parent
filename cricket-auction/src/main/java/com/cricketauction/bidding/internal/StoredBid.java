package com.cricketauction.bidding.internal;

import java.time.Instant;

/** A saved {@code bidding_bid} row of a sold lot (FEAT-023, read by FEAT-020). */
record StoredBid(int seq, long teamId, long amount, Instant placedAt) {
}
