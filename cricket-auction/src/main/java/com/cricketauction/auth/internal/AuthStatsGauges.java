package com.cricketauction.auth.internal;

import com.cricketauction.common.metrics.BusinessMetrics;
import com.cricketauction.common.metrics.CachedSnapshot;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.ToLongFunction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Totals read from the auth tables for Grafana: accounts, new and active users, signed-in devices and the OTP texts
 * counted against the daily cap. Read from the database, so they survive restarts (unlike the counters in
 * {@link AuthMetrics}). "Active" means the app used a session (login or token refresh) in the window; an open app
 * refreshes its access token every 15 minutes, so the 30-minute window is the "live users now" figure.
 */
@Component
class AuthStatsGauges {

    static final Duration LIVE_WINDOW = Duration.ofMinutes(30);
    static final Duration DAY = Duration.ofDays(1);
    static final Duration WEEK = Duration.ofDays(7);

    record AuthStats(long users, long newDay, long newWeek, long activeLive, long activeDay, long activeWeek,
                     long sessions, long smsDay) {
        static final AuthStats EMPTY = new AuthStats(0, 0, 0, 0, 0, 0, 0, 0);
    }

    private final JdbcClient jdbc;

    AuthStatsGauges(JdbcClient jdbc, Clock clock, MeterRegistry registry, OtpProperties otp,
                    @Value("${app.metrics.db-refresh:30s}") Duration refresh) {
        this.jdbc = jdbc;
        CachedSnapshot<AuthStats> stats = new CachedSnapshot<>("auth", () -> read(clock.instant()), refresh, clock,
                AuthStats.EMPTY);
        String users = BusinessMetrics.PREFIX + "users";
        gauge(registry, stats, users + ".registered", null, "Registered accounts", AuthStats::users);
        gauge(registry, stats, users + ".new", "24h", "Accounts created in the window", AuthStats::newDay);
        gauge(registry, stats, users + ".new", "7d", "Accounts created in the window", AuthStats::newWeek);
        gauge(registry, stats, users + ".active", "30m", "Users who used the app in the window", AuthStats::activeLive);
        gauge(registry, stats, users + ".active", "24h", "Users who used the app in the window", AuthStats::activeDay);
        gauge(registry, stats, users + ".active", "7d", "Users who used the app in the window", AuthStats::activeWeek);
        gauge(registry, stats, BusinessMetrics.PREFIX + "sessions.active", null,
                "Signed-in devices (refresh tokens not revoked or expired)", AuthStats::sessions);
        gauge(registry, stats, BusinessMetrics.PREFIX + "auth.otp.sms.last24h", null,
                "OTP texts in the last 24 hours, as counted against the daily cap", AuthStats::smsDay);
        Gauge.builder(BusinessMetrics.PREFIX + "auth.otp.sms.daily.cap", otp::dailySmsCap)
                .description("Most OTP texts allowed in 24 hours").register(registry);
    }

    private static void gauge(MeterRegistry registry, CachedSnapshot<AuthStats> stats, String name, String window,
                              String description, ToLongFunction<AuthStats> value) {
        Gauge.Builder<?> builder = Gauge.builder(name, () -> value.applyAsLong(stats.get())).description(description);
        if (window != null) {
            builder.tag("window", window);
        }
        builder.register(registry);
    }

    AuthStats read(Instant now) {
        return jdbc.sql("""
                        select
                          (select count(*) from auth_user) as users,
                          (select count(*) from auth_user where created_at > :day) as new_day,
                          (select count(*) from auth_user where created_at > :week) as new_week,
                          (select count(distinct user_id) from auth_refresh_token where last_used_at > :live) as live,
                          (select count(distinct user_id) from auth_refresh_token where last_used_at > :day) as act_day,
                          (select count(distinct user_id) from auth_refresh_token where last_used_at > :week) as act_week,
                          (select count(*) from auth_refresh_token
                            where revoked_at is null and expires_at > :now) as sessions,
                          (select count(*) from auth_otp_request
                            where outcome in ('PENDING','SENT','SEND_FAILED') and created_at > :day) as sms_day
                        """)
                .param("now", Timestamp.from(now))
                .param("live", Timestamp.from(now.minus(LIVE_WINDOW)))
                .param("day", Timestamp.from(now.minus(DAY)))
                .param("week", Timestamp.from(now.minus(WEEK)))
                .query((rs, n) -> new AuthStats(rs.getLong("users"), rs.getLong("new_day"), rs.getLong("new_week"),
                        rs.getLong("live"), rs.getLong("act_day"), rs.getLong("act_week"), rs.getLong("sessions"),
                        rs.getLong("sms_day")))
                .single();
    }
}
