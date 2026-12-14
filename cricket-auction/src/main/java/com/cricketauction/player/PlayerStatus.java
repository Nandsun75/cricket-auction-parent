package com.cricketauction.player;

/** Lifecycle status of a player within an auction (FEAT-004 BR-7, BR-8). */
public enum PlayerStatus {
    AVAILABLE,
    IN_BIDDING,
    SOLD,
    UNSOLD
}
