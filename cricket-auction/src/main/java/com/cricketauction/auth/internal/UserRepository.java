package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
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

    private static final org.springframework.jdbc.core.RowMapper<UserRow> USER_MAPPER = (rs, n) ->
            new UserRow(rs.getLong("id"), rs.getString("first_name"), rs.getString("last_name"));
}
