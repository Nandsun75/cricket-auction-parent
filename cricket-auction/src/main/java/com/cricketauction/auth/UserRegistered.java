package com.cricketauction.auth;

/**
 * Domain event published inside the registration verification transaction when a new user account is
 * created (ADR-0023, FEAT-022). Listeners should use
 * {@code @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)} so the event is only
 * handled after the transaction commits.
 */
public record UserRegistered(long userId, String phoneE164) {
}
