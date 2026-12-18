package com.cricketauction.player;

/**
 * Outcome of {@link PlayerLots#putUp(long, long)}: putting up a player the auctioneer chose (FEAT-024 BR-2, BR-4).
 */
public sealed interface ChosenPutUp {

    /** The chosen player was AVAILABLE and is now IN_BIDDING. */
    record PutUp(PlayerLot player) implements ChosenPutUp {
    }

    /** No player with that id belongs to the auction. */
    record NotFound() implements ChosenPutUp {
    }

    /** The player belongs to the auction but is not AVAILABLE; nothing was changed. */
    record NotAvailable(PlayerStatus status) implements ChosenPutUp {
    }
}
