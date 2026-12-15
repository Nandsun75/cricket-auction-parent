package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionCompleted;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * In-memory registry of per-auction live states and locks (ADR-0022).
 * Evicts an auction's state on {@link AuctionCompleted} so COMPLETED auctions are never cached.
 */
@Component
class LiveAuctionStore {

    private final ConcurrentMap<Long, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final ConcurrentMap<Long, AuctionLiveState> states = new ConcurrentHashMap<>();

    ReentrantLock lockFor(long auctionId) {
        return locks.computeIfAbsent(auctionId, id -> new ReentrantLock());
    }

    AuctionLiveState get(long auctionId) {
        return states.get(auctionId);
    }

    void put(long auctionId, AuctionLiveState state) {
        states.put(auctionId, state);
    }

    void evict(long auctionId) {
        ReentrantLock lock = lockFor(auctionId);
        lock.lock();
        try {
            states.remove(auctionId);
            locks.remove(auctionId, lock);
        } finally {
            lock.unlock();
        }
    }

    @EventListener
    void onAuctionCompleted(AuctionCompleted event) {
        evict(event.auctionId());
    }

    /** Package-private test hook to simulate an application restart clearing JVM memory. */
    void clearForTest() {
        states.clear();
        locks.clear();
    }
}
