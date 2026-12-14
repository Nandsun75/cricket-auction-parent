package com.cricketauction.player.internal;

import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.time.Instant;

/**
 * HTTP response shape for a player. {@link Owner} includes {@code phone} (even when {@code null});
 * {@link Public} omits the {@code phone} key completely (FEAT-004 BR-3, ADR-0017).
 */
sealed interface PlayerResponse permits PlayerResponse.Owner, PlayerResponse.Public {

    long id();

    record Owner(
            long id,
            String auctionId,
            String firstName,
            String lastName,
            PlayerRole role,
            String phone,
            Long basePrice,
            PlayerStatus status,
            String photoUrl,
            long version,
            Instant createdAt,
            Instant updatedAt) implements PlayerResponse {
    }

    record Public(
            long id,
            String auctionId,
            String firstName,
            String lastName,
            PlayerRole role,
            Long basePrice,
            PlayerStatus status,
            String photoUrl,
            long version,
            Instant createdAt,
            Instant updatedAt) implements PlayerResponse {
    }
}
