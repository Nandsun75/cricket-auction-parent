package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class AuthStatsGaugesTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Autowired
    JdbcClient jdbc;

    @Test
    void countsUsersActiveSessionsAndTextsInEachWindow() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuthStatsGauges gauges = new AuthStatsGauges(jdbc, Clock.fixed(NOW, ZoneOffset.UTC), registry, otp(),
                Duration.ofSeconds(30));
        AuthStatsGauges.AuthStats before = gauges.read(NOW);

        long hourOld = user("+919876500201", NOW.minus(Duration.ofHours(1)));
        long daysOld = user("+919876500202", NOW.minus(Duration.ofDays(3)));
        long monthOld = user("+919876500203", NOW.minus(Duration.ofDays(30)));
        // live now, and an earlier phone of the same user replaced by a newer login (one active session per user)
        session(hourOld, NOW.minus(Duration.ofMinutes(10)), NOW.plus(Duration.ofDays(30)), null);
        session(hourOld, NOW.minus(Duration.ofMinutes(20)), NOW.plus(Duration.ofDays(30)),
                NOW.minus(Duration.ofMinutes(10)));
        // used today, then signed out
        session(daysOld, NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofDays(30)), NOW.minus(Duration.ofHours(1)));
        // used this week, expired since
        session(monthOld, NOW.minus(Duration.ofDays(5)), NOW.minus(Duration.ofDays(1)), null);
        text("SENT", NOW.minus(Duration.ofHours(1)));
        text("SEND_FAILED", NOW.minus(Duration.ofHours(3)));
        text("TEST_CODE", NOW.minus(Duration.ofHours(1)));
        text("SENT", NOW.minus(Duration.ofDays(2)));

        AuthStatsGauges.AuthStats after = gauges.read(NOW);

        assertThat(after.users() - before.users()).isEqualTo(3);
        assertThat(after.newDay() - before.newDay()).isEqualTo(1);
        assertThat(after.newWeek() - before.newWeek()).isEqualTo(2);
        assertThat(after.activeLive() - before.activeLive()).isEqualTo(1);
        assertThat(after.activeDay() - before.activeDay()).isEqualTo(2);
        assertThat(after.activeWeek() - before.activeWeek()).isEqualTo(3);
        assertThat(after.sessions() - before.sessions()).isEqualTo(1);
        assertThat(after.smsDay() - before.smsDay()).isEqualTo(2);

        assertThat(registry.get("cricket.users.active").tag("window", "30m").gauge().value())
                .isEqualTo(after.activeLive());
        assertThat(registry.get("cricket.auth.otp.sms.daily.cap").gauge().value()).isEqualTo(1000);
    }

    private long user(String phone, Instant createdAt) {
        return jdbc.sql("""
                        insert into auth_user (phone_e164, first_name, created_at, last_login_at)
                        values (:phone, 'Test', :at, :at) returning id""")
                .param("phone", phone)
                .param("at", Timestamp.from(createdAt))
                .query(Long.class).single();
    }

    private void session(long userId, Instant lastUsed, Instant expires, Instant revoked) {
        jdbc.sql("""
                        insert into auth_refresh_token (user_id, token_hash, created_at, last_used_at, expires_at, revoked_at)
                        values (:user, :hash, :used, :used, :expires, :revoked)""")
                .param("user", userId)
                .param("hash", UUID.randomUUID().toString().getBytes())
                .param("used", Timestamp.from(lastUsed))
                .param("expires", Timestamp.from(expires))
                .param("revoked", revoked == null ? null : Timestamp.from(revoked))
                .update();
    }

    private void text(String outcome, Instant at) {
        jdbc.sql("""
                        insert into auth_otp_request (id, purpose, phone_e164, client_ip, outcome, created_at, expires_at)
                        values (:id, 'LOGIN', '+919876500299', '127.0.0.1'::inet, :outcome, :at, :expires)""")
                .param("id", UUID.randomUUID())
                .param("outcome", outcome)
                .param("at", Timestamp.from(at))
                .param("expires", Timestamp.from(at.plus(Duration.ofMinutes(5))))
                .update();
    }

    private static OtpProperties otp() {
        return new OtpProperties(Duration.ofSeconds(30), Duration.ofMinutes(5), 3, new OtpProperties.PerIp(20),
                new OtpProperties.PerNumber(5, 10, 10), 1000, List.of(), "");
    }
}
