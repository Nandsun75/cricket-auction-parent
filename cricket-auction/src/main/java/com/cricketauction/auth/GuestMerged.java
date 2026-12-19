package com.cricketauction.auth;

/**
 * Domain event published inside the login verification transaction when a guest logs in to an existing account
 * (FEAT-030 BR-3, ADR-0026): the guest user {@code guestUserId} and its sessions are deleted, and its auctions
 * belong to {@code userId} from now on. Listeners must use
 * {@code @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)}.
 */
public record GuestMerged(long guestUserId, long userId) {
}
