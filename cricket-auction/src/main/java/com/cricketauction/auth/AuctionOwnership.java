package com.cricketauction.auth;

import java.util.Collection;
import java.util.Set;

/**
 * SPI implemented by the {@code auction} module so the daily guest clean-up of {@code auth} keeps every guest who
 * owns an auction, in any status, without {@code auth} reading auction tables (FEAT-029 BR-6, ADR-0026).
 */
public interface AuctionOwnership {

    /** The ids among {@code userIds} that own at least one auction. */
    Set<Long> ownersWithAuctions(Collection<Long> userIds);
}
