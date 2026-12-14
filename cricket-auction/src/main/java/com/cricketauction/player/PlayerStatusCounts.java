package com.cricketauction.player;

/** Counts of players per status in an auction (FEAT-004 BR-11a). */
public record PlayerStatusCounts(int available, int inBidding, int sold, int unsold) {
}
