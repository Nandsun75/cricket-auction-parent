package com.cricketauction.player.internal;

import com.cricketauction.player.PlayerRole;

/** Player entry in the all-players results list (FEAT-015 BR-4, BR-5). Omits {@code basePrice} and {@code phone}. */
record PlayerResultItem(
        long playerId,
        String firstName,
        String lastName,
        PlayerRole role,
        String photoUrl,
        String result,
        Long soldPrice,
        SoldTeamItem soldTeam) {
}
