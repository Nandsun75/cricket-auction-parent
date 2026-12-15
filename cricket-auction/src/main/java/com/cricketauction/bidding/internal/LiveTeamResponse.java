package com.cricketauction.bidding.internal;

/** Team purse and bidding eligibility projection inside {@link LiveStateResponse} (FEAT-007 BR-6, BR-7). */
record LiveTeamResponse(
        long teamId,
        String name,
        String logoUrl,
        long remaining,
        int squadSize,
        int maxPlayers,
        Long maxBid,
        Boolean canBid) {
}
