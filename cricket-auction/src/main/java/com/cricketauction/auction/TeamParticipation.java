package com.cricketauction.auction;

/** Summary of the caller's team in an auction when they hold the {@link ParticipationRole#TEAM_OWNER} role. */
public record TeamParticipation(long id, String name, String ownerStatus) {
}
