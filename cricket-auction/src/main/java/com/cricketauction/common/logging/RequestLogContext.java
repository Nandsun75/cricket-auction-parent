package com.cricketauction.common.logging;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Collects everything that happens during one API request, so that {@link FinalLogFilter} can write it
 * as a single {@code final_log} event. Thread-safe: executor tasks started by the request add to it too.
 */
public final class RequestLogContext {

    private final String requestId;
    private final Instant startedAt;
    private final long startNanos;
    private final List<Map<String, Object>> events = new ArrayList<>();
    private final Set<String> threads = new LinkedHashSet<>();
    private volatile String userId;
    private volatile String role;
    private volatile String errorClass;
    private volatile String errorMessage;
    private volatile String errorCode;

    RequestLogContext(String requestId) {
        this.requestId = requestId;
        this.startedAt = Instant.now();
        this.startNanos = System.nanoTime();
        touchThread();
    }

    public String requestId() {
        return requestId;
    }

    Instant startedAt() {
        return startedAt;
    }

    long elapsedMs() {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** Adds a lifecycle event, e.g. type {@code db}, name {@code auction.insert}. */
    public void addEvent(String type, String name, Long durationMs, String detail) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", type);
        event.put("name", name);
        if (durationMs != null) {
            event.put("durationMs", durationMs);
        }
        if (detail != null) {
            event.put("detail", detail);
        }
        event.put("thread", Thread.currentThread().getName());
        event.put("atMs", elapsedMs());
        synchronized (events) {
            events.add(event);
        }
        touchThread();
    }

    void touchThread() {
        synchronized (threads) {
            threads.add(Thread.currentThread().getName());
        }
    }

    public void setUser(String userId, String role) {
        this.userId = userId;
        this.role = role;
    }

    public void setError(Throwable error, String errorCode) {
        this.errorClass = error.getClass().getName();
        this.errorMessage = error.getMessage();
        this.errorCode = errorCode;
    }

    boolean hasError() {
        return errorClass != null;
    }

    List<Map<String, Object>> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    List<String> threads() {
        synchronized (threads) {
            return List.copyOf(threads);
        }
    }

    String userId() {
        return userId;
    }

    String role() {
        return role;
    }

    String errorClass() {
        return errorClass;
    }

    String errorMessage() {
        return errorMessage;
    }

    String errorCode() {
        return errorCode;
    }
}
