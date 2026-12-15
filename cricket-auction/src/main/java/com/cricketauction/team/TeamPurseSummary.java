package com.cricketauction.team;

/**
 * Per-team purse projection returned by {@link TeamPurses#pursesOf(long)} for live bidding max-bid
 * calculation and live state snapshots (FEAT-006 BR-5, FEAT-007).
 */
public record TeamPurseSummary(
        long teamId,
        String name,
        String logoUrl,
        long ownerUserId,
        long remaining,
        int squadSize,
        int maxPlayers) {
}
