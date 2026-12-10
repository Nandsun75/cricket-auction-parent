package com.cricketauction.common.logging;

import java.util.function.Supplier;

/**
 * Static entry point for adding lifecycle events to the current request's {@code final_log}.
 * Safe to call outside a request (it does nothing then).
 *
 * <pre>{@code
 * var auction = FinalLog.timed("db", "auction.findById", () -> jdbc.query(...));
 * FinalLog.event("blob", "photo.upload");
 * }</pre>
 */
public final class FinalLog {

    private static final ThreadLocal<RequestLogContext> CURRENT = new ThreadLocal<>();

    private FinalLog() {
    }

    public static RequestLogContext current() {
        return CURRENT.get();
    }

    static void bind(RequestLogContext context) {
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
            context.touchThread();
        }
    }

    static void clear() {
        CURRENT.remove();
    }

    public static void event(String type, String name) {
        event(type, name, null);
    }

    public static void event(String type, String name, String detail) {
        RequestLogContext context = CURRENT.get();
        if (context != null) {
            context.addEvent(type, name, null, detail);
        }
    }

    /** Runs {@code work}, recording it as an event with its duration (also when it throws). */
    public static <T> T timed(String type, String name, Supplier<T> work) {
        long start = System.nanoTime();
        String outcome = "ok";
        try {
            return work.get();
        } catch (RuntimeException e) {
            outcome = "failed: " + e.getClass().getSimpleName();
            throw e;
        } finally {
            RequestLogContext context = CURRENT.get();
            if (context != null) {
                context.addEvent(type, name, (System.nanoTime() - start) / 1_000_000, outcome);
            }
        }
    }

    public static void timed(String type, String name, Runnable work) {
        timed(type, name, () -> {
            work.run();
            return null;
        });
    }

    public static void user(String userId, String role) {
        RequestLogContext context = CURRENT.get();
        if (context != null) {
            context.setUser(userId, role);
        }
    }

    public static void error(Throwable error, String errorCode) {
        RequestLogContext context = CURRENT.get();
        if (context != null) {
            context.setError(error, errorCode);
        }
    }
}
