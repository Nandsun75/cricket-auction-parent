package com.cricketauction.bidding.internal;

import java.time.Instant;

/** A saved {@code bidding_lot} row: the lot in which a player was sold (FEAT-023, read by FEAT-020). */
record StoredLot(long openingPrice, Instant openedAt) {
}
