package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * FEAT-016 BR-8: the migration on seeded data. Migrates to the version before it, seeds users with several active
 * sessions (including identical {@code last_used_at}), then migrates on: the most recently used session stays,
 * ties go to the highest id, the others are replaced by NEW_LOGIN, and the unique index exists.
 */
class SingleSessionMigrationTest {

    private static final String BEFORE = "202612181100";
    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void start() {
        postgres = new PostgreSQLContainer(DockerImageName.parse(TestcontainersConfiguration.POSTGRES_IMAGE));
        postgres.start();
    }

    @AfterAll
    static void stop() {
        postgres.stop();
    }

    private static Flyway flyway(String target) {
        var config = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration");
        return (target == null ? config : config.target(target)).load();
    }

    @Test
    void keepsTheMostRecentlyUsedSessionPerUserAndLabelsTheOthers() throws SQLException {
        flyway(BEFORE).migrate();
        try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword())) {
            long three = user(c, "+919876500301");
            long tied = user(c, "+919876500302");
            long single = user(c, "+919876500303");
            long loggedOut = user(c, "+919876500304");
            session(c, three, "a1", "2026-12-10 10:00:00+00", null);
            session(c, three, "a2", "2026-12-12 10:00:00+00", null); // newest use: stays
            session(c, three, "a3", "2026-12-11 10:00:00+00", null);
            session(c, tied, "b1", "2026-12-12 10:00:00+00", null);
            session(c, tied, "b2", "2026-12-12 10:00:00+00", null); // same instant, higher id: stays
            session(c, single, "c1", "2026-12-12 10:00:00+00", null);
            session(c, loggedOut, "d1", "2026-12-01 10:00:00+00", "2026-12-02 10:00:00+00"); // already revoked
            session(c, loggedOut, "d2", "2026-12-12 10:00:00+00", null);

            flyway(null).migrate();

            assertThat(state(c, "a1")).isEqualTo("NEW_LOGIN");
            assertThat(state(c, "a2")).isEqualTo("ACTIVE");
            assertThat(state(c, "a3")).isEqualTo("NEW_LOGIN");
            assertThat(state(c, "b1")).isEqualTo("NEW_LOGIN");
            assertThat(state(c, "b2")).isEqualTo("ACTIVE");
            assertThat(state(c, "c1")).isEqualTo("ACTIVE");
            assertThat(state(c, "d1")).as("an earlier revocation keeps no reason").isEqualTo("REVOKED");
            assertThat(state(c, "d2")).isEqualTo("ACTIVE");
            // the replaced rows keep their expiry, so the old phone still gets SESSION_REPLACED until then
            try (PreparedStatement ps = c.prepareStatement(
                    "select expires_at = '2027-03-01 00:00:00+00' from auth_refresh_token where token_hash = ?")) {
                ps.setBytes(1, "a1".getBytes());
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next() && rs.getBoolean(1)).isTrue();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "select count(*) from pg_indexes where indexname = 'auth_refresh_token_one_active_uk'");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(1);
            }
        }
    }

    private static long user(Connection c, String phone) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "insert into auth_user (phone_e164, first_name, created_at, last_login_at) "
                        + "values (?, 'Test', now(), now()) returning id")) {
            ps.setString(1, phone);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void session(Connection c, long userId, String hash, String lastUsed, String revokedAt)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "insert into auth_refresh_token (user_id, token_hash, created_at, last_used_at, expires_at, revoked_at) "
                        + "values (?, ?, ?::timestamptz, ?::timestamptz, '2027-03-01 00:00:00+00', ?::timestamptz)")) {
            ps.setLong(1, userId);
            ps.setBytes(2, hash.getBytes());
            ps.setString(3, lastUsed);
            ps.setString(4, lastUsed);
            ps.setString(5, revokedAt);
            ps.executeUpdate();
        }
    }

    private static String state(Connection c, String hash) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "select revoked_at, revoked_reason from auth_refresh_token where token_hash = ?")) {
            ps.setBytes(1, hash.getBytes());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getTimestamp(1) == null) {
                    return "ACTIVE";
                }
                return rs.getString(2) == null ? "REVOKED" : rs.getString(2);
            }
        }
    }
}
