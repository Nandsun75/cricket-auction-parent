package com.cricketauction.player.internal;

import com.cricketauction.player.PlayerRole;

/** Sold player entry in the MVP results list (FEAT-015 BR-3, BR-5). Omits {@code basePrice} and {@code phone}. */
record MvpResultItem(
        long rank,
        long playerId,
        String firstName,
        String lastName,
        PlayerRole role,
        String photoUrl,
        long soldPrice,
        SoldTeamItem soldTeam) {
}
