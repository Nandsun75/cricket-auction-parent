package com.cricketauction.player;

/**
 * Captain or vice-captain of a team, held only by a retained player (ADR-0027). FEAT-027 keeps it {@code null};
 * FEAT-028 sets it.
 */
public enum Captaincy {
    CAPTAIN,
    VICE_CAPTAIN
}
