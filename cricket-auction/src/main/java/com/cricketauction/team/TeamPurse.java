package com.cricketauction.team;

/**
 * Snapshot of a team's purse (FEAT-006 BR-2, BR-3).
 */
public record TeamPurse(
        long budget,
        long spent,
        long remaining,
        int squadSize,
        int maxPlayers) {

    public static TeamPurse of(long budget, long spent, int squadSize, int maxPlayers) {
        return new TeamPurse(budget, spent, budget - spent, squadSize, maxPlayers);
    }
}
