package com.cricketauction.bidding.internal;

import com.cricketauction.player.PlayerRole;

/** Player projection inside {@link LiveLotResponse} (FEAT-007 BR-6). */
record LivePlayerResponse(
        long id,
        String firstName,
        String lastName,
        PlayerRole role,
        String photoUrl,
        Long basePrice) {
}
