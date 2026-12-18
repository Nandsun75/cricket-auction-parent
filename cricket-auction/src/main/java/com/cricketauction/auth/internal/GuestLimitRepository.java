package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL for the guest counters (FEAT-029, ADR-0026): {@code auth_guest_request} (guest sessions per client IP) and
 * {@code auth_guest_lookup} (phone lookups per guest). Neither table holds a phone number or a token.
 */
@Repository
class GuestLimitRepository {

    private final JdbcClient jdbc;

    GuestLimitRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Serializes concurrent checks of one counter across pods until the transaction ends. */
    void lock(String key) {
        FinalLog.timed("db", "auth.guest.lock", () -> jdbc
                .sql("select count(*) from (select pg_advisory_xact_lock(hashtextextended(:key, 0))) t")
                .param("key", key)
                .query(Long.class).single());
    }

    /** Takes the lock only if nobody holds it (the daily clean-up runs on one pod). */
    boolean tryLock(String key) {
        return FinalLog.timed("db", "auth.guest.tryLock", () -> jdbc
                .sql("select pg_try_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", key)
                .query(Boolean.class).single());
    }

    List<Instant> findIpRequestTimes(String clientIp, Instant since) {
        return FinalLog.timed("db", "auth.guest.findByIp", () -> jdbc
                .sql("select created_at from auth_guest_request where client_ip = cast(:ip as inet) "
                        + "and created_at > :since order by created_at")
                .param("ip", clientIp).param("since", Timestamp.from(since))
                .query((rs, n) -> rs.getTimestamp("created_at").toInstant()).list());
    }

    void insertRequest(String clientIp, Instant now) {
        FinalLog.timed("db", "auth.guest.insertRequest", () -> jdbc
                .sql("insert into auth_guest_request(client_ip, created_at) values (cast(:ip as inet), :now)")
                .param("ip", clientIp).param("now", Timestamp.from(now))
                .update());
    }

    List<Instant> findLookupTimes(long userId, Instant since) {
        return FinalLog.timed("db", "auth.guest.findLookups", () -> jdbc
                .sql("select created_at from auth_guest_lookup where user_id = :userId "
                        + "and created_at > :since order by created_at")
                .param("userId", userId).param("since", Timestamp.from(since))
                .query((rs, n) -> rs.getTimestamp("created_at").toInstant()).list());
    }

    void insertLookup(long userId, Instant now) {
        FinalLog.timed("db", "auth.guest.insertLookup", () -> jdbc
                .sql("insert into auth_guest_lookup(user_id, created_at) values (:userId, :now)")
                .param("userId", userId).param("now", Timestamp.from(now))
                .update());
    }

    /** Counter rows older than the window are no longer needed; deleted in bounded batches. */
    int deleteOlderThan(Instant before, int limit) {
        return FinalLog.timed("db", "auth.guest.cleanupCounters", () -> jdbc
                .sql("delete from auth_guest_request where id in (select id from auth_guest_request "
                        + "where created_at < :before limit :limit)")
                .param("before", Timestamp.from(before)).param("limit", limit)
                .update()
                + jdbc.sql("delete from auth_guest_lookup where id in (select id from auth_guest_lookup "
                        + "where created_at < :before limit :limit)")
                .param("before", Timestamp.from(before)).param("limit", limit)
                .update());
    }
}
