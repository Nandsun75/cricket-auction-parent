package com.cricketauction.auth.internal;

import com.cricketauction.auth.UserSummary;
import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code auth_user}. */
@Repository
class UserRepository {

    record UserRow(long id, String firstName, String lastName) {
    }

    /** The caller's own account for {@code GET /me}: the raw phone is {@code null} for a guest (ADR-0026). */
    record ProfileRow(long id, String firstName, String lastName, String phoneE164, boolean guest) {
    }

    private final JdbcClient jdbc;

    UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the account; empty when the number already has one (the unique constraint decides, race-free). */
    Optional<UserRow> insertIfAbsent(String phoneE164, String firstName, String lastName, Instant now) {
        return FinalLog.timed("db", "auth.user.insert", () -> jdbc
                .sql("insert into auth_user(phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "values (:phone, :first, :last, :now, :now) "
                        + "on conflict on constraint auth_user_phone_uk do nothing "
                        + "returning id, first_name, last_name")
                .param("phone", phoneE164).param("first", firstName).param("last", lastName)
                .param("now", Timestamp.from(now))
                .query(USER_MAPPER).optional());
    }

    /** A guest account: no phone, kind GUEST (FEAT-029, ADR-0026). */
    UserRow insertGuest(String firstName, String lastName, Instant now) {
        return FinalLog.timed("db", "auth.user.insertGuest", () -> jdbc
                .sql("insert into auth_user(kind, phone_e164, first_name, last_name, created_at, last_login_at) "
                        + "values ('GUEST', null, :first, :last, :now, :now) "
                        + "returning id, first_name, last_name")
                .param("first", firstName).param("last", lastName)
                .param("now", Timestamp.from(now))
                .query(USER_MAPPER).single());
    }

    /** Whether the user exists and is still a guest (ADR-0026); used for every guest access token. */
    boolean isGuest(long id) {
        return FinalLog.timed("db", "auth.user.isGuest", () -> jdbc
                .sql("select exists(select 1 from auth_user where id = :id and kind = 'GUEST')")
                .param("id", id)
                .query(Boolean.class).single());
    }

    /** Locks the guest row until the transaction ends; empty when the user is gone or no longer a guest. */
    boolean lockGuest(long id) {
        return FinalLog.timed("db", "auth.user.lockGuest", () -> jdbc
                .sql("select id from auth_user where id = :id and kind = 'GUEST' for update")
                .param("id", id)
                .query(Long.class).optional()).isPresent();
    }

    /**
     * Turns the guest into a registered user in place, same id (FEAT-030 BR-2): phone, names, kind REGISTERED.
     * Empty when the number already has an account (or the guest is gone), so the caller merges instead.
     */
    Optional<UserRow> upgradeGuest(long id, String phoneE164, String firstName, String lastName, Instant now) {
        return FinalLog.timed("db", "auth.user.upgradeGuest", () -> jdbc
                .sql("update auth_user set kind = 'REGISTERED', phone_e164 = :phone, first_name = :first, "
                        + "last_name = :last, last_login_at = :now "
                        + "where id = :id and kind = 'GUEST' "
                        + "and not exists (select 1 from auth_user where phone_e164 = :phone) "
                        + "returning id, first_name, last_name")
                .param("id", id).param("phone", phoneE164).param("first", firstName).param("last", lastName)
                .param("now", Timestamp.from(now))
                .query(USER_MAPPER).optional());
    }

    /** Deletes a guest after a merge (FEAT-030 BR-3); its sessions and lookup counters go with it. */
    int deleteGuest(long id) {
        return FinalLog.timed("db", "auth.user.deleteGuest", () -> jdbc
                .sql("delete from auth_user where id = :id and kind = 'GUEST'")
                .param("id", id)
                .update());
    }

    Optional<ProfileRow> findProfile(long id) {
        return FinalLog.timed("db", "auth.user.findProfile", () -> jdbc
                .sql("select id, first_name, last_name, phone_e164, kind = 'GUEST' as guest from auth_user "
                        + "where id = :id")
                .param("id", id)
                .query((rs, n) -> new ProfileRow(rs.getLong("id"), rs.getString("first_name"),
                        rs.getString("last_name"), rs.getString("phone_e164"), rs.getBoolean("guest")))
                .optional());
    }

    /**
     * Guests with no activity since {@code inactiveSince}: neither their creation nor the last use of any of
     * their sessions (a refresh or logout) is newer (BR-6). Ids above {@code afterId}, ascending, at most
     * {@code limit} (keyset paging, so guests kept for their auctions do not come back in the next page).
     */
    List<Long> findInactiveGuestIds(Instant inactiveSince, long afterId, int limit) {
        return FinalLog.timed("db", "auth.user.findInactiveGuests", () -> jdbc
                .sql("select u.id from auth_user u where u.kind = 'GUEST' and u.id > :afterId "
                        + "and u.last_login_at < :since and not exists (select 1 from auth_refresh_token t "
                        + "where t.user_id = u.id and t.last_used_at >= :since) "
                        + "order by u.id limit :limit")
                .param("since", Timestamp.from(inactiveSince)).param("afterId", afterId).param("limit", limit)
                .query(Long.class).list());
    }

    /** Deletes the given guests if they are still inactive; sessions and lookup counters go with them. */
    int deleteInactiveGuests(Collection<Long> ids, Instant inactiveSince) {
        if (ids.isEmpty()) {
            return 0;
        }
        return FinalLog.timed("db", "auth.user.deleteGuests", () -> jdbc
                .sql("delete from auth_user u where u.id in (:ids) and u.kind = 'GUEST' "
                        + "and u.last_login_at < :since and not exists (select 1 from auth_refresh_token t "
                        + "where t.user_id = u.id and t.last_used_at >= :since)")
                .param("ids", ids).param("since", Timestamp.from(inactiveSince))
                .update());
    }

    boolean existsByPhone(String phoneE164) {
        return FinalLog.timed("db", "auth.user.exists", () -> jdbc
                .sql("select exists(select 1 from auth_user where phone_e164 = :phone)")
                .param("phone", phoneE164)
                .query(Boolean.class).single());
    }

    Optional<UserRow> touchLogin(String phoneE164, Instant now) {
        return FinalLog.timed("db", "auth.user.touchLogin", () -> jdbc
                .sql("update auth_user set last_login_at = :now where phone_e164 = :phone "
                        + "returning id, first_name, last_name")
                .param("now", Timestamp.from(now)).param("phone", phoneE164)
                .query(USER_MAPPER).optional());
    }

    Optional<UserSummary> findByPhone(String phoneE164) {
        return FinalLog.timed("db", "auth.user.findByPhone", () -> jdbc
                .sql("select id, first_name, last_name, phone_e164 from auth_user where phone_e164 = :phone")
                .param("phone", phoneE164)
                .query(SUMMARY_MAPPER).optional());
    }

    Optional<UserSummary> findById(long id) {
        return FinalLog.timed("db", "auth.user.findById", () -> jdbc
                .sql("select id, first_name, last_name, phone_e164 from auth_user where id = :id")
                .param("id", id)
                .query(SUMMARY_MAPPER).optional());
    }

    List<UserSummary> findByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Set<Long> uniqueIds = ids.stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
        if (uniqueIds.isEmpty()) {
            return List.of();
        }
        return FinalLog.timed("db", "auth.user.findByIds", () -> jdbc
                .sql("select id, first_name, last_name, phone_e164 from auth_user where id in (:ids)")
                .param("ids", uniqueIds)
                .query(SUMMARY_MAPPER).list());
    }

    /** Masks {@code +919876543210} as {@code 98******10} so raw E.164 phones stay inside {@code auth}. */
    static String maskPhone(String phoneE164) {
        if (phoneE164 == null) {
            return null;
        }
        String local = phoneE164.startsWith("+91") && phoneE164.length() == 13
                ? phoneE164.substring(3)
                : phoneE164;
        if (local.length() < 4) {
            return "*".repeat(local.length());
        }
        return local.substring(0, 2) + "*".repeat(local.length() - 4) + local.substring(local.length() - 2);
    }

    private static final RowMapper<UserRow> USER_MAPPER = (rs, n) ->
            new UserRow(rs.getLong("id"), rs.getString("first_name"), rs.getString("last_name"));

    private static final RowMapper<UserSummary> SUMMARY_MAPPER = (rs, n) -> new UserSummary(
            rs.getLong("id"),
            rs.getString("first_name"),
            rs.getString("last_name"),
            maskPhone(rs.getString("phone_e164")));
}
