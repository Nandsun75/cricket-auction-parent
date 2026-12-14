package com.cricketauction.auction.internal;

/** One entry of the auctioneer's {@code actionItems} on a DRAFT auction (FEAT-017 BR-11, E1-Q79). */
record ActionItem(Code code, int count, String message) {

    /** Declaration order is the order the items are listed in. */
    enum Code {
        ADD_TEAMS,
        OWNERS_PENDING,
        OWNERS_REJECTED,
        ADD_PLAYERS
    }
}
