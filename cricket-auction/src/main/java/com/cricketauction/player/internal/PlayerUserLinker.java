package com.cricketauction.player.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserRegistered;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.common.logging.FinalLog;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Links player rows to the registered user with the same phone (FEAT-021): on every add or edit (BR-1, BR-2)
 * and, for players added before the user existed, when that user registers (BR-3).
 */
@Component
class PlayerUserLinker {

    private static final Logger log = LoggerFactory.getLogger(PlayerUserLinker.class);

    /** Only Indian mobile numbers can belong to a registered user (BR-1). */
    private static final Pattern LINKABLE_PHONE = Pattern.compile("^[6-9][0-9]{9}$");
    private static final String COUNTRY_PREFIX = "+91";

    private final PlayerRepository repository;
    private final UserDirectory userDirectory;
    private final AuctionDirectory auctionDirectory;
    private final TransactionTemplate newTransaction;

    PlayerUserLinker(PlayerRepository repository, UserDirectory userDirectory, AuctionDirectory auctionDirectory,
                     PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.userDirectory = userDirectory;
        this.auctionDirectory = auctionDirectory;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * The id of the registered user with this 10-digit phone, or {@code null} when the phone is missing, is not
     * an Indian mobile number or nobody has registered with it. Never refuses a save (BR-1).
     */
    Long userIdFor(String phone) {
        if (phone == null || !LINKABLE_PHONE.matcher(phone).matches()) {
            return null;
        }
        return userDirectory.findByPhone(COUNTRY_PREFIX + phone).map(UserSummary::id).orElse(null);
    }

    /**
     * Links the unlinked players with the new user's phone in DRAFT and LIVE auctions (BR-3). Runs after the
     * registration commits, in its own transaction, so the user's next auction list already shows them. The
     * transaction is opened inside the {@code try} so that no failure, not even one at commit, reaches the
     * registration.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onUserRegistered(UserRegistered event) {
        try {
            String phone = localPhone(event.phoneE164());
            if (phone == null) {
                return;
            }
            Integer linked = newTransaction.execute(status -> link(event.userId(), phone));
            FinalLog.event("player", "player.linked", "count=" + (linked == null ? 0 : linked));
        } catch (RuntimeException e) {
            log.warn("Linking players to new user {} failed", event.userId(), e);
        }
    }

    private int link(long userId, String phone) {
        List<Long> candidates = repository.findUnlinkedAuctionIdsByPhone(phone);
        if (candidates.isEmpty()) {
            return 0;
        }
        Map<Long, AuctionStatus> statuses = auctionDirectory.findStatusesByIds(candidates);
        List<Long> open = candidates.stream()
                .filter(id -> {
                    AuctionStatus status = statuses.get(id);
                    return status == AuctionStatus.DRAFT || status == AuctionStatus.LIVE;
                })
                .toList();
        return repository.linkUnlinked(open, phone, userId);
    }

    private static String localPhone(String phoneE164) {
        if (phoneE164 == null || !phoneE164.startsWith(COUNTRY_PREFIX)) {
            return null;
        }
        String local = phoneE164.substring(COUNTRY_PREFIX.length());
        return LINKABLE_PHONE.matcher(local).matches() ? local : null;
    }
}
