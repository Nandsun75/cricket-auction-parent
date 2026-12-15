package com.cricketauction.player;

/**
 * Domain event published inside the make-available transaction when an {@code UNSOLD} player is
 * returned to {@code AVAILABLE} (FEAT-019 BR-3). Listeners should use
 * {@code @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)} so SSE broadcasts only
 * fire after the transaction commits.
 */
public record PlayerMadeAvailable(long auctionId, long playerId) {
}
