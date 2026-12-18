package com.cricketauction.player;

import java.time.Instant;

/**
 * Read-only player projection exposed to {@code bidding} for live lot handling and player cards
 * without leaking {@code player_player} internals (FEAT-004 BR-11a). A {@code retained} player is SOLD before the
 * auction started, without a lot or bids (FEAT-027, ADR-0027).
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
        long version,
        boolean retained,
        Captaincy captaincy) {

    /** A player that is not retained. */
    public PlayerLot(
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
        this(id, auctionId, firstName, lastName, role, basePrice, status, hasPhoto, soldPrice, soldTeamId, soldAt,
                version, false, null);
    }
}
