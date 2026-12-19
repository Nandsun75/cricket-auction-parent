package com.cricketauction.auction.internal;

import com.cricketauction.auth.GuestMerged;
import com.cricketauction.common.logging.FinalLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves a merged guest's auctions to the account the guest logged in to (FEAT-030 BR-3, ADR-0026). Runs after the
 * login commits, in its own transaction, before the login response is sent, so the user's next auction list
 * already shows them (AC-6). The login has already checked that the two do not both own a LIVE auction (BR-4).
 * A failure is logged and never reaches the login.
 */
@Component
class GuestMergeListener {

    private static final Logger log = LoggerFactory.getLogger(GuestMergeListener.class);

    private final AuctionRepository repository;
    private final TransactionTemplate newTransaction;

    GuestMergeListener(AuctionRepository repository, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onGuestMerged(GuestMerged event) {
        try {
            Integer moved = newTransaction.execute(status ->
                    repository.reassignOwner(event.guestUserId(), event.userId()));
            FinalLog.event("domain", "auction.guest-merged", "count=" + (moved == null ? 0 : moved));
        } catch (RuntimeException e) {
            log.warn("Moving the auctions of merged guest {} to user {} failed", event.guestUserId(),
                    event.userId(), e);
        }
    }
}
