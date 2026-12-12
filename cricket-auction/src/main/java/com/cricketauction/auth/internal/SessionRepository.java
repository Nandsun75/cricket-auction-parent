package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code auth_refresh_token}: one row per device session (ADR-0016). */
@Repository
class SessionRepository {

    private final JdbcClient jdbc;

    SessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insert(long userId, byte[] tokenHash, Instant now, Instant expiresAt) {
        FinalLog.timed("db", "auth.session.insert", () -> jdbc
                .sql("insert into auth_refresh_token(user_id, token_hash, created_at, last_used_at, expires_at) "
                        + "values (:userId, :hash, :now, :now, :expiresAt)")
                .param("userId", userId).param("hash", tokenHash)
                .param("now", Timestamp.from(now)).param("expiresAt", Timestamp.from(expiresAt))
                .update());
    }

    /** Housekeeping at login: expired and revoked sessions of this user are dropped (no scheduler). */
    void deleteDeadSessions(long userId, Instant now) {
        FinalLog.timed("db", "auth.session.cleanup", () -> jdbc
                .sql("delete from auth_refresh_token where user_id = :userId "
                        + "and (revoked_at is not null or expires_at <= :now)")
                .param("userId", userId).param("now", Timestamp.from(now))
                .update());
    }
}
