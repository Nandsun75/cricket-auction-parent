package com.cricketauction.auth.internal;

import com.cricketauction.auth.AuctionOwnership;
import com.cricketauction.common.logging.FinalLog;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Daily clean-up of guests with no auction and no activity for {@code app.auth.guest.inactive-lifetime} (default
 * 30 days, FEAT-029 BR-6). Runs on one pod at a time (advisory lock); their sessions and lookup counters go with
 * them (ON DELETE CASCADE). Old guest counter rows are dropped too. Logs counts only, never ids or phones.
 */
@Component
class GuestCleanupJob {

    static final int BATCH = 500;
    private static final Logger log = LoggerFactory.getLogger(GuestCleanupJob.class);

    private final UserRepository users;
    private final GuestLimitRepository limits;
    private final ObjectProvider<AuctionOwnership> ownership;
    private final GuestProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;

    GuestCleanupJob(UserRepository users, GuestLimitRepository limits, ObjectProvider<AuctionOwnership> ownership,
                    GuestProperties props, TransactionTemplate tx, Clock clock) {
        this.users = users;
        this.limits = limits;
        this.ownership = ownership;
        this.props = props;
        this.tx = tx;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.auth.guest.cleanup-cron:0 30 3 * * *}", zone = "${app.auth.guest.cleanup-zone:UTC}")
    void scheduled() {
        try {
            run();
        } catch (RuntimeException e) {
            log.warn("guest clean-up failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Returns the number of guests deleted. */
    int run() {
        AuctionOwnership owners = ownership.getIfAvailable();
        if (owners == null) {
            // without the auction module we cannot tell who owns an auction: delete nobody
            return 0;
        }
        Integer deleted = tx.execute(status -> {
            if (!limits.tryLock("guest-cleanup")) {
                return 0;
            }
            Instant now = clock.instant();
            Instant inactiveSince = now.minus(props.inactiveLifetime());
            limits.deleteOlderThan(now.minus(GuestService.DAY), 10_000);
            int total = 0;
            long afterId = 0;
            while (true) {
                List<Long> candidates = users.findInactiveGuestIds(inactiveSince, afterId, BATCH);
                if (candidates.isEmpty()) {
                    break;
                }
                Set<Long> keep = owners.ownersWithAuctions(candidates);
                List<Long> gone = candidates.stream().filter(id -> !keep.contains(id)).toList();
                total += users.deleteInactiveGuests(gone, inactiveSince);
                if (candidates.size() < BATCH) {
                    break;
                }
                afterId = candidates.getLast();
            }
            return total;
        });
        int count = deleted == null ? 0 : deleted;
        FinalLog.event("auth", "guest.cleanup", "deleted=" + count);
        log.info("guest clean-up deleted {} inactive guests", count);
        return count;
    }

    /** Turns on {@code @Scheduled} for the application (first scheduled job). */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingConfig {
    }
}
