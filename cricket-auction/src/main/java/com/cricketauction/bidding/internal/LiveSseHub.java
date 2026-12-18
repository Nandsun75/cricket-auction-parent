package com.cricketauction.bidding.internal;

import com.cricketauction.common.web.ApiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * In-memory SSE channel registry, connection limiter, ordered per-auction dispatcher, heartbeat
 * scheduler (FEAT-018, ADR-0022) and viewer count tick (FEAT-026).
 */
@Component
class LiveSseHub {

    static final String VIEWERS_EVENT = "viewers";
    private static final int VIEWERS_UNKNOWN = -1;

    private final LiveSseProperties properties;
    private final ConcurrentMap<Long, AuctionChannel> channels = new ConcurrentHashMap<>();
    private final AtomicInteger totalConnections = new AtomicInteger(0);
    private final ScheduledExecutorService heartbeatScheduler;

    private record DispatchTask(
            String eventName,
            long seq,
            Object payload,
            List<SseSession> targets,
            boolean completeAfterSend) {
    }

    private final class AuctionChannel {
        private final List<SseSession> sessions = new ArrayList<>();
        private final ConcurrentLinkedQueue<DispatchTask> queue = new ConcurrentLinkedQueue<>();
        private final ReentrantLock drainLock = new ReentrantLock();
        private final AtomicInteger activeConnections = new AtomicInteger(0);
        /** Viewer count last sent to this auction's streams; {@link #VIEWERS_UNKNOWN} while no stream is registered. */
        private final AtomicInteger lastSentViewers = new AtomicInteger(VIEWERS_UNKNOWN);

        void addSession(SseSession session) {
            synchronized (sessions) {
                sessions.add(session);
            }
        }

        void removeSession(SseSession session) {
            synchronized (sessions) {
                sessions.remove(session);
            }
        }

        List<SseSession> snapshotSessions() {
            synchronized (sessions) {
                return sessions.isEmpty() ? List.of() : List.copyOf(sessions);
            }
        }

        List<SseSession> drainSessions() {
            synchronized (sessions) {
                if (sessions.isEmpty()) {
                    return List.of();
                }
                List<SseSession> copy = List.copyOf(sessions);
                sessions.clear();
                return copy;
            }
        }
    }

    final class SseSession {
        private final AuctionChannel channel;
        private final SseEmitter emitter;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private SseSession(AuctionChannel channel, SseEmitter emitter) {
            this.channel = channel;
            this.emitter = emitter;
        }

        SseEmitter emitter() {
            return emitter;
        }

        boolean isReleased() {
            return released.get();
        }

        /**
         * Adds the session to its auction's broadcast list. The first stream of an idle auction takes the
         * snapshot's viewer count as the last count sent, so a lone viewer gets no redundant {@code viewers} event.
         */
        void register(int snapshotViewers) {
            if (!released.get()) {
                channel.addSession(this);
                channel.lastSentViewers.compareAndSet(VIEWERS_UNKNOWN, snapshotViewers);
            }
        }

        void releaseSlot() {
            if (released.compareAndSet(false, true)) {
                channel.removeSession(this);
                channel.activeConnections.decrementAndGet();
                totalConnections.decrementAndGet();
            }
        }
    }

    LiveSseHub(LiveSseProperties properties) {
        this.properties = properties;
        this.heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    @PostConstruct
    void startHeartbeat() {
        // One tick (every 5 s, or at the heartbeat interval when shorter) writes the heartbeat comment to every
        // stream, so closed streams are noticed and released, then sends changed viewer counts (FEAT-018 BR-5,
        // FEAT-026 BR-3). Comments therefore arrive at least as often as the configured heartbeat interval.
        long tickMs = properties.viewersInterval().toMillis();
        heartbeatScheduler.scheduleAtFixedRate(this::tickSafe, tickMs, tickMs, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void destroy() {
        heartbeatScheduler.shutdownNow();
    }

    SseSession acquireSession(long auctionId) {
        AuctionChannel channel = channels.computeIfAbsent(auctionId, id -> new AuctionChannel());
        reserveTotalConnection();
        try {
            reserveAuctionConnection(channel);
        } catch (RuntimeException e) {
            totalConnections.decrementAndGet();
            throw e;
        }

        SseEmitter emitter = new SseEmitter(0L);
        SseSession session = new SseSession(channel, emitter);
        emitter.onCompletion(session::releaseSlot);
        emitter.onTimeout(() -> {
            session.releaseSlot();
            completeQuietly(emitter);
        });
        emitter.onError(ex -> session.releaseSlot());
        return session;
    }

    void sendSnapshotAndRegister(SseSession session, LiveStateResponse snapshot, boolean keepOpen) {
        try {
            session.emitter().send(SseEmitter.event()
                    .id(String.valueOf(snapshot.seq()))
                    .name("snapshot")
                    .data(snapshot, MediaType.APPLICATION_JSON));
            if (keepOpen) {
                session.register(snapshot.viewers());
            } else {
                // A snapshot-only stream (COMPLETED auction) frees its slot now, so it never stays in the count.
                session.releaseSlot();
                session.emitter().complete();
            }
        } catch (IOException | RuntimeException e) {
            session.releaseSlot();
            completeQuietly(session.emitter());
            if (e instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Failed to initialize SSE snapshot", e);
        }
    }

    /** Enqueues an event while holding the per-auction lock so targets and {@code seq} order stay exact. */
    void enqueue(long auctionId, String eventName, long seq, Object payload, boolean completeAfterSend) {
        AuctionChannel channel = channels.get(auctionId);
        if (channel == null) {
            return;
        }
        List<SseSession> targets = completeAfterSend ? channel.drainSessions() : channel.snapshotSessions();
        if (targets.isEmpty()) {
            return;
        }
        channel.queue.add(new DispatchTask(eventName, seq, payload, targets, completeAfterSend));
    }

    /** Drains queued events outside the per-auction lock so slow clients never stall bidding. */
    void drain(long auctionId) {
        AuctionChannel channel = channels.get(auctionId);
        if (channel == null || channel.queue.isEmpty()) {
            return;
        }
        if (!channel.drainLock.tryLock()) {
            return;
        }
        try {
            while (true) {
                DispatchTask task = channel.queue.poll();
                if (task == null) {
                    break;
                }
                sendTask(task);
            }
        } finally {
            channel.drainLock.unlock();
        }
        if (!channel.queue.isEmpty()) {
            drain(auctionId);
        }
    }

    int totalConnections() {
        return totalConnections.get();
    }

    /** Auctions with at least one open stream. */
    int watchedAuctions() {
        int watched = 0;
        for (AuctionChannel channel : channels.values()) {
            if (channel.activeConnections.get() > 0) {
                watched++;
            }
        }
        return watched;
    }

    int auctionConnections(long auctionId) {
        AuctionChannel channel = channels.get(auctionId);
        return channel == null ? 0 : channel.activeConnections.get();
    }

    private void reserveTotalConnection() {
        while (true) {
            int current = totalConnections.get();
            if (current >= properties.maxConnectionsPerInstance()) {
                throw connectionsFull();
            }
            if (totalConnections.compareAndSet(current, current + 1)) {
                return;
            }
        }
    }

    private void reserveAuctionConnection(AuctionChannel channel) {
        while (true) {
            int current = channel.activeConnections.get();
            if (current >= properties.maxConnectionsPerAuction()) {
                throw connectionsFull();
            }
            if (channel.activeConnections.compareAndSet(current, current + 1)) {
                return;
            }
        }
    }

    private static ApiException connectionsFull() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LIVE_CONNECTIONS_FULL",
                "Live updates connection limit reached; poll /live/state instead.");
    }

    private static void sendTask(DispatchTask task) {
        for (SseSession session : task.targets()) {
            if (session.isReleased()) {
                continue;
            }
            try {
                session.emitter().send(SseEmitter.event()
                        .id(String.valueOf(task.seq()))
                        .name(task.eventName())
                        .data(task.payload(), MediaType.APPLICATION_JSON));
                if (task.completeAfterSend()) {
                    session.releaseSlot();
                    completeQuietly(session.emitter());
                }
            } catch (IOException | IllegalStateException ignored) {
                session.releaseSlot();
                completeQuietly(session.emitter());
            }
        }
    }

    private void tickSafe() {
        try {
            tick();
        } catch (Throwable ignored) {
            // Keep daemon heartbeat scheduler alive across unexpected errors.
        }
    }

    /** Heartbeat first: a write to a closed stream fails and releases its slot before the count is taken. */
    void tick() {
        sendHeartbeats();
        sendViewerCounts();
    }

    private void sendHeartbeats() {
        for (AuctionChannel channel : channels.values()) {
            for (SseSession session : channel.snapshotSessions()) {
                if (session.isReleased()) {
                    continue;
                }
                try {
                    session.emitter().send(SseEmitter.event().comment("heartbeat"));
                } catch (IOException | IllegalStateException ignored) {
                    session.releaseSlot();
                    completeQuietly(session.emitter());
                }
            }
        }
    }

    /**
     * Sends {@code viewers} to every open stream of an auction whose connection count changed since the
     * count last sent to it (FEAT-026 BR-3); nothing is sent when the count is unchanged.
     */
    void sendViewerCounts() {
        for (AuctionChannel channel : channels.values()) {
            List<SseSession> sessions = channel.snapshotSessions();
            if (sessions.isEmpty()) {
                channel.lastSentViewers.set(VIEWERS_UNKNOWN);
                continue;
            }
            int count = Math.max(0, channel.activeConnections.get());
            if (channel.lastSentViewers.getAndSet(count) == count) {
                continue;
            }
            ViewersEventPayload payload = new ViewersEventPayload(count);
            for (SseSession session : sessions) {
                if (session.isReleased()) {
                    continue;
                }
                try {
                    session.emitter().send(SseEmitter.event()
                            .name(VIEWERS_EVENT)
                            .data(payload, MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException ignored) {
                    session.releaseSlot();
                    completeQuietly(session.emitter());
                }
            }
        }
    }

    private static void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Emitter may already be completed or disconnected.
        }
    }
}
