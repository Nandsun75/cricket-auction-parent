package com.cricketauction.auth;

/**
 * SPI implemented by the {@code auction} module so a guest merge can refuse a login when the guest and the
 * existing account both own a {@code LIVE} auction (FEAT-030 BR-4, ADR-0018 one live auction per owner), without
 * {@code auth} reading auction tables.
 */
public interface LiveAuctionOwnership {

    /** Whether the user owns an auction that is {@code LIVE} right now. */
    boolean ownsLiveAuction(long userId);
}
