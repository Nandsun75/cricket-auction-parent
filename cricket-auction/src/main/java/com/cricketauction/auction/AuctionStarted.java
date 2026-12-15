package com.cricketauction.auction;

import java.time.Instant;

/**
 * Published after the commit of a successful {@code POST /api/v1/auctions/{id}/start} (FEAT-008 BR-6).
 * No consumer in EPIC-001.
 *
 * @param auctionId        internal auction id
 * @param scheduledStartAt the planned start
 * @param startedAt        the server time of the Start
 * @param startedEarly     {@code startedAt} is before {@code scheduledStartAt}
 */
public record AuctionStarted(long auctionId, Instant scheduledStartAt, Instant startedAt, boolean startedEarly) {
}
