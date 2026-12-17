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
