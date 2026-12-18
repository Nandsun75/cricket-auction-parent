package com.cricketauction.player.internal;

import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * HTTP response shape for a player. {@link Owner} includes {@code phone} (even when {@code null});
 * {@link Public} omits the {@code phone} key completely (FEAT-004 BR-3, ADR-0017).
 * A {@code SOLD} player also carries {@code soldPrice}, {@code soldTeamId} and {@code soldAt}, so a team's squad
 * can show what each player cost while the auction is still LIVE; for any other status those keys are left out.
 * {@code retained} and {@code captaincy} are always present (FEAT-027 API contract, ADR-0027); {@code captaincy}
 * is {@code null} unless a retained player is captain or vice-captain.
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
            @JsonInclude(JsonInclude.Include.NON_NULL) Long soldPrice,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long soldTeamId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Instant soldAt,
            long version,
            Instant createdAt,
            Instant updatedAt,
            boolean retained,
            @JsonInclude(JsonInclude.Include.ALWAYS) Captaincy captaincy) implements PlayerResponse {

        /** A player that is not retained. */
        Owner(long id, String auctionId, String firstName, String lastName, PlayerRole role, String phone,
              Long basePrice, PlayerStatus status, String photoUrl, Long soldPrice, Long soldTeamId, Instant soldAt,
              long version, Instant createdAt, Instant updatedAt) {
            this(id, auctionId, firstName, lastName, role, phone, basePrice, status, photoUrl, soldPrice, soldTeamId,
                    soldAt, version, createdAt, updatedAt, false, null);
        }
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
            @JsonInclude(JsonInclude.Include.NON_NULL) Long soldPrice,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long soldTeamId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Instant soldAt,
            long version,
            Instant createdAt,
            Instant updatedAt,
            boolean retained,
            @JsonInclude(JsonInclude.Include.ALWAYS) Captaincy captaincy) implements PlayerResponse {

        /** A player that is not retained. */
        Public(long id, String auctionId, String firstName, String lastName, PlayerRole role, Long basePrice,
               PlayerStatus status, String photoUrl, Long soldPrice, Long soldTeamId, Instant soldAt, long version,
               Instant createdAt, Instant updatedAt) {
            this(id, auctionId, firstName, lastName, role, basePrice, status, photoUrl, soldPrice, soldTeamId, soldAt,
                    version, createdAt, updatedAt, false, null);
        }
    }
}
