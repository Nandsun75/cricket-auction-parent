package com.cricketauction.player;

import java.time.Instant;

/**
 * Read-only player projection exposed to {@code bidding} for live lot handling and player cards
 * without leaking {@code player_player} internals (FEAT-004 BR-11a).
 */
public record PlayerLot(
        long id,
        long auctionId,
        String firstName,
        String lastName,
        PlayerRole role,
        Long basePrice,
        PlayerStatus status,
        boolean hasPhoto,
        Long soldPrice,
        Long soldTeamId,
        Instant soldAt,
        long version) {
}
