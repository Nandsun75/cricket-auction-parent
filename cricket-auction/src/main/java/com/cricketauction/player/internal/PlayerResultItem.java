package com.cricketauction.player.internal;

import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerRole;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Player entry in the all-players results list (FEAT-015 BR-4, BR-5). Omits {@code basePrice} and {@code phone}.
 * {@code retained} marks a player kept by a team before the auction, {@code captaincy} its captain role
 * (FEAT-027 BR-10, ADR-0027). Both keys appear only on a retained player, so other entries keep the FEAT-015 keys.
 */
record PlayerResultItem(
        long playerId,
        String firstName,
        String lastName,
        PlayerRole role,
        String photoUrl,
        String result,
        Long soldPrice,
        SoldTeamItem soldTeam,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean retained,
        @JsonInclude(JsonInclude.Include.NON_NULL) Captaincy captaincy) {

    /** An entry for a player that is not retained. */
    PlayerResultItem(
            long playerId,
            String firstName,
            String lastName,
            PlayerRole role,
            String photoUrl,
            String result,
            Long soldPrice,
            SoldTeamItem soldTeam) {
        this(playerId, firstName, lastName, role, photoUrl, result, soldPrice, soldTeam, false, null);
    }
}
