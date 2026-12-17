package com.cricketauction.auction;

/** One participation record returned by a {@link ParticipationProvider} for a user. */
public record AuctionParticipation(long auctionId, ParticipationRole role, TeamParticipation team) {
}
