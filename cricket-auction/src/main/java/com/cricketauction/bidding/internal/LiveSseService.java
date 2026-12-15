package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionCompleted;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.bidding.LiveEventPublisher;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerMadeAvailable;
import com.cricketauction.player.PlayerStatusCounts;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE stream subscription, {@code player-available} broadcast hook and {@link AuctionCompleted}
 * stream termination (FEAT-018, ADR-0022).
 */
@Service
class LiveSseService implements LiveEventPublisher {

    private final AuctionDirectory auctionDirectory;
    private final PlayerLots playerLots;
    private final LiveAuctionStore store;
    private final LiveStateLoader stateLoader;
    private final LiveSseHub hub;

    LiveSseService(
            AuctionDirectory auctionDirectory,
            PlayerLots playerLots,
            LiveAuctionStore store,
            LiveStateLoader stateLoader,
            LiveSseHub hub) {
        this.auctionDirectory = auctionDirectory;
        this.playerLots = playerLots;
        this.store = store;
        this.stateLoader = stateLoader;
        this.hub = hub;
    }

    SseEmitter subscribe(String publicId) {
        AuctionRef auction = auctionDirectory.find(publicId);

        ReentrantLock lock = store.lockFor(auction.id());
        lock.lock();
        try {
            LiveSseHub.SseSession session = hub.acquireSession(auction.id());
            try {
                AuctionLiveState live = store.get(auction.id());
                if (live == null) {
                    AuctionRef fresh = auctionDirectory.findById(auction.id());
                    if (fresh.status() == AuctionStatus.LIVE) {
                        live = stateLoader.loadAndRecoverLiveState(fresh);
                        store.put(fresh.id(), live);
                        hub.sendSnapshotAndRegister(session, live.snapshot(), true);
                    } else {
                        LiveStateResponse snapshot = stateLoader.buildDbSnapshot(fresh);
                        hub.sendSnapshotAndRegister(session, snapshot, fresh.status() == AuctionStatus.DRAFT);
                    }
                } else {
                    stateLoader.refreshLiveTeamsAndCountsIfOpen(auction.id(), live);
                    hub.sendSnapshotAndRegister(session, live.snapshot(), true);
                }
                FinalLog.event("bidding", "sse.opened", "auctionId=" + publicId);
                return session.emitter();
            } catch (RuntimeException | Error e) {
                session.releaseSlot();
                throw e;
            }
        } finally {
            lock.unlock();
            hub.drain(auction.id());
        }
    }

    @Override
    public void publishPlayerAvailable(long auctionId, long playerId) {
        ReentrantLock lock = store.lockFor(auctionId);
        lock.lock();
        try {
            AuctionLiveState live = store.get(auctionId);
            if (live == null) {
                AuctionRef fresh = auctionDirectory.findById(auctionId);
                if (fresh.status() != AuctionStatus.LIVE) {
                    return;
                }
                live = stateLoader.loadAndRecoverLiveState(fresh);
                store.put(fresh.id(), live);
            }
            PlayerStatusCounts counts = playerLots.statusCounts(auctionId);
            PlayerAvailableEventPayload payload = live.recordPlayerAvailable(playerId, counts);
            hub.enqueue(auctionId, "player-available", payload.seq(), payload, false);
        } finally {
            lock.unlock();
            hub.drain(auctionId);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onPlayerMadeAvailable(PlayerMadeAvailable event) {
        publishPlayerAvailable(event.auctionId(), event.playerId());
    }

    /** Runs before {@link LiveAuctionStore#onAuctionCompleted} so {@code seq} is read before eviction. */
    @EventListener
    @Order(Ordered.HIGHEST_PRECEDENCE)
    void onAuctionCompleted(AuctionCompleted event) {
        ReentrantLock lock = store.lockFor(event.auctionId());
        lock.lock();
        try {
            AuctionLiveState live = store.get(event.auctionId());
            long seq = live != null ? live.nextSeq() : 1L;
            PlayerStatusCounts counts = playerLots.statusCounts(event.auctionId());
            AuctionCompletedEventPayload payload = new AuctionCompletedEventPayload(
                    seq, AuctionStatus.COMPLETED, event.completedAt(), counts);
            hub.enqueue(event.auctionId(), "auction-completed", seq, payload, true);
        } finally {
            lock.unlock();
            hub.drain(event.auctionId());
        }
    }
}
