package com.cricketauction.auction;

/**
 * Roles a user can hold in an auction (FEAT-002 BR-17, ADR-0023).
 * Declaration order defines the canonical {@code myRoles} response order.
 */
public enum ParticipationRole {
    AUCTIONEER,
    TEAM_OWNER,
    PLAYER
}
