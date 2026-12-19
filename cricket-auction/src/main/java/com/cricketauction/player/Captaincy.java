package com.cricketauction.player;

/**
 * Badge of a retained player (ADR-0027). {@code CAPTAIN} and {@code VICE_CAPTAIN} are stored; {@code RETAINED}
 * (FEAT-036) is only shown for a retained player without a badge and is never stored (the column allows only the
 * two stored values).
 */
public enum Captaincy {
    CAPTAIN,
    VICE_CAPTAIN,
    RETAINED;

    /** The value shown for a player: {@code RETAINED} for a retained player without a badge, else the stored one. */
    public static Captaincy shown(boolean retained, Captaincy stored) {
        return retained && stored == null ? RETAINED : stored;
    }
}
