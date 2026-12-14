package com.cricketauction.auction;

import java.util.List;

/**
 * SPI implemented by {@code team} (FEAT-017) and {@code player} (FEAT-021) to report the auctions a
 * user takes part in without creating a cycle from {@code auction} (ADR-0023, FEAT-002 BR-20).
 */
public interface ParticipationProvider {

    List<AuctionParticipation> participations(long userId);
}
