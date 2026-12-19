package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code auth_refresh_token}: one row per device session (ADR-0016). */
@Repository
class SessionRepository {

    /** A session row locked for a refresh or logout; the hashes are never logged. */
    record SessionRow(long id, long userId, byte[] tokenHash, Instant rotatedAt, Instant graceUsedAt,
                      Instant expiresAt, Instant revokedAt, boolean guest, String revokedReason) {

        /** A registered user's session that is not revoked by a newer login. */
        SessionRow(long id, long userId, byte[] tokenHash, Instant rotatedAt, Instant graceUsedAt,
                   Instant expiresAt, Instant revokedAt) {
            this(id, userId, tokenHash, rotatedAt, graceUsedAt, expiresAt, revokedAt, false, null);
        }

        SessionRow(long id, long userId, byte[] tokenHash, Instant rotatedAt, Instant graceUsedAt,
                   Instant expiresAt, Instant revokedAt, boolean guest) {
            this(id, userId, tokenHash, rotatedAt, graceUsedAt, expiresAt, revokedAt, guest, null);
        }

        /** True when a newer login ended this session and the row has not yet expired (BR-3, BR-8a). */
        boolean replacedAt(Instant now) {
            return revokedAt != null && NEW_LOGIN.equals(revokedReason) && expiresAt.isAfter(now);
        }
    }

    static final String NEW_LOGIN = "NEW_LOGIN";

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

    /**
     * Housekeeping at login: only this user's expired sessions are dropped (no scheduler). Revoked rows stay until
     * they would have expired, so the old phone still gets SESSION_REPLACED (FEAT-016 BR-8).
     */
    void deleteDeadSessions(long userId, Instant now) {
        FinalLog.timed("db", "auth.session.cleanup", () -> jdbc
                .sql("delete from auth_refresh_token where user_id = :userId and expires_at <= :now")
                .param("userId", userId).param("now", Timestamp.from(now))
                .update());
    }

    /** Locks the user row so two simultaneous logins of one user run one after the other (FEAT-016 BR-1). */
    void lockUser(long userId) {
        FinalLog.timed("db", "auth.user.lock", () -> jdbc
                .sql("select id from auth_user where id = :userId for update")
                .param("userId", userId)
                .query(Long.class).optional());
    }

    /** A new login replaces every other active session of the user; returns how many were revoked (BR-1). */
    int revokeOthers(long userId, Instant now) {
        return FinalLog.timed("db", "auth.session.replace", () -> jdbc
                .sql("update auth_refresh_token set revoked_at = :now, revoked_reason = 'NEW_LOGIN' "
                        + "where user_id = :userId and revoked_at is null")
                .param("now", Timestamp.from(now)).param("userId", userId)
                .update());
    }

    /**
     * The session row the given (hashed) refresh token belongs to: as its current token or as the token just
     * replaced by it (the grace window). Locks the row so two concurrent refreshes serialize (AC-5).
     */
    Optional<SessionRow> findForUpdate(byte[] hash) {
        return FinalLog.timed("db", "auth.session.findForRefresh", () -> jdbc
                .sql("select t.id, t.user_id, t.token_hash, t.rotated_at, t.grace_used_at, t.expires_at, "
                        + "t.revoked_at, t.revoked_reason, u.kind = 'GUEST' as guest "
                        + "from auth_refresh_token t join auth_user u on u.id = t.user_id "
                        + "where t.token_hash = :hash or t.previous_token_hash = :hash "
                        + "order by t.expires_at desc limit 1 for update of t")
                .param("hash", hash)
                .query((rs, n) -> new SessionRow(rs.getLong("id"), rs.getLong("user_id"), rs.getBytes("token_hash"),
                        rs.getTimestamp("rotated_at") == null ? null : rs.getTimestamp("rotated_at").toInstant(),
                        rs.getTimestamp("grace_used_at") == null ? null : rs.getTimestamp("grace_used_at").toInstant(),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant(),
                        rs.getBoolean("guest"), rs.getString("revoked_reason")))
                .optional());
    }

    /** Replaces the session's refresh token (rotation, BR-2/BR-3). {@code graceUsedAt} non-null marks the grace use. */
    boolean rotate(long id, byte[] newHash, byte[] replacedHash, Instant now, Instant expiresAt, Instant graceUsedAt) {
        return FinalLog.timed("db", "auth.session.rotate", () -> jdbc
                .sql("update auth_refresh_token set token_hash = :newHash, previous_token_hash = :replacedHash, "
                        + "rotated_at = :now, grace_used_at = :graceUsedAt, last_used_at = :now, expires_at = :expiresAt "
                        + "where id = :id and revoked_at is null")
                .param("newHash", newHash).param("replacedHash", replacedHash)
                .param("now", Timestamp.from(now)).param("graceUsedAt",
                        graceUsedAt == null ? null : Timestamp.from(graceUsedAt))
                .param("expiresAt", Timestamp.from(expiresAt)).param("id", id)
                .update()) > 0;
    }

    /** Reuse outside the grace rules ends the session (BR-4); the reason is {@code REUSE}. */
    void revoke(long id, Instant now) {
        FinalLog.timed("db", "auth.session.revoke", () -> jdbc
                .sql("update auth_refresh_token set revoked_at = :now, revoked_reason = 'REUSE' "
                        + "where id = :id and revoked_at is null")
                .param("now", Timestamp.from(now)).param("id", id)
                .update());
    }

    /** Logout: ends the session of this user that the token currently identifies (BR-6). */
    int revokeActive(byte[] hash, long userId, Instant now) {
        return FinalLog.timed("db", "auth.session.revoke", () -> jdbc
                .sql("update auth_refresh_token set revoked_at = :now, revoked_reason = 'LOGOUT', "
                        + "last_used_at = :now "
                        + "where token_hash = :hash and user_id = :userId and revoked_at is null and expires_at > :now")
                .param("now", Timestamp.from(now)).param("hash", hash).param("userId", userId)
                .update());
    }
}
