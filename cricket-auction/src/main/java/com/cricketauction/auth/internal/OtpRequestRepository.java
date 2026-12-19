package com.cricketauction.auth.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code auth_otp_request}: the challenge of each OTP request and the counters of the limits. */
@Repository
class OtpRequestRepository {

    /** A request of one number: when it was made, tries used, whether a right code was entered. */
    record PhoneRow(Instant createdAt, String outcome, int attempts, boolean consumed) {
        int wrongTries() {
            return attempts - (consumed ? 1 : 0);
        }

        boolean startedCode() {
            return !"NOT_REGISTERED".equals(outcome);
        }
    }

    /** The challenge after one try was counted. */
    record CountedTry(String phoneE164, String firstName, String lastName, String outcome, int attempts,
                      int maxAttempts, Long guestUserId) {

        /** A challenge requested without a guest token. */
        CountedTry(String phoneE164, String firstName, String lastName, String outcome, int attempts,
                   int maxAttempts) {
            this(phoneE164, firstName, lastName, outcome, attempts, maxAttempts, null);
        }
    }

    private final JdbcClient jdbc;

    OtpRequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Serializes concurrent requests for one number across pods until the transaction ends. */
    void lockNumber(String phoneE164) {
        FinalLog.timed("db", "auth.otp.lock", () -> jdbc
                .sql("select count(*) from (select pg_advisory_xact_lock(hashtextextended(:key, 0))) t")
                .param("key", "otp:" + phoneE164)
                .query(Long.class).single());
    }

    List<Instant> findIpRequestTimes(String clientIp, Instant since) {
        return FinalLog.timed("db", "auth.otp.findByIp", () -> jdbc
                .sql("select created_at from auth_otp_request where client_ip = cast(:ip as inet) "
                        + "and created_at > :since order by created_at")
                .param("ip", clientIp).param("since", Timestamp.from(since))
                .query((rs, n) -> rs.getTimestamp("created_at").toInstant()).list());
    }

    List<PhoneRow> findPhoneRows(String phoneE164, Instant since) {
        return FinalLog.timed("db", "auth.otp.findByPhone", () -> jdbc
                .sql("select created_at, outcome, attempts, consumed_at from auth_otp_request "
                        + "where phone_e164 = :phone and created_at > :since order by created_at")
                .param("phone", phoneE164).param("since", Timestamp.from(since))
                .query((rs, n) -> new PhoneRow(rs.getTimestamp("created_at").toInstant(), rs.getString("outcome"),
                        rs.getInt("attempts"), rs.getTimestamp("consumed_at") != null)).list());
    }

    /** Codes that cost an SMS in the window (not test numbers, not login refusals). */
    long countSmsSince(Instant since) {
        return FinalLog.timed("db", "auth.otp.countSms", () -> jdbc
                .sql("select count(*) from auth_otp_request where outcome in ('PENDING','SENT','SEND_FAILED') "
                        + "and created_at > :since")
                .param("since", Timestamp.from(since))
                .query(Long.class).single());
    }

    void supersedeLiveChallenges(String phoneE164, Instant now) {
        FinalLog.timed("db", "auth.otp.supersede", () -> jdbc
                .sql("update auth_otp_request set superseded_at = :now where phone_e164 = :phone "
                        + "and consumed_at is null and superseded_at is null")
                .param("now", Timestamp.from(now)).param("phone", phoneE164)
                .update());
    }

    void insert(UUID id, String purpose, String phoneE164, String firstName, String lastName, String clientIp,
                String outcome, Instant createdAt, Instant expiresAt, int maxAttempts) {
        insert(id, purpose, phoneE164, firstName, lastName, clientIp, outcome, createdAt, expiresAt, maxAttempts,
                null);
    }

    /** {@code guestUserId} is the guest whose token came with the request (FEAT-030), or {@code null}. */
    void insert(UUID id, String purpose, String phoneE164, String firstName, String lastName, String clientIp,
                String outcome, Instant createdAt, Instant expiresAt, int maxAttempts, Long guestUserId) {
        FinalLog.timed("db", "auth.otp.insert", () -> jdbc
                .sql("insert into auth_otp_request(id, purpose, phone_e164, first_name, last_name, client_ip, outcome, "
                        + "created_at, expires_at, max_attempts, guest_user_id) "
                        + "values (:id, :purpose, :phone, :first, :last, cast(:ip as inet), :outcome, "
                        + ":createdAt, :expiresAt, :maxAttempts, :guest)")
                .param("id", id).param("purpose", purpose).param("phone", phoneE164)
                .param("first", firstName).param("last", lastName).param("ip", clientIp)
                .param("outcome", outcome).param("createdAt", Timestamp.from(createdAt))
                .param("expiresAt", expiresAt == null ? null : Timestamp.from(expiresAt))
                .param("maxAttempts", maxAttempts)
                .param("guest", guestUserId)
                .update());
    }

    void markSent(UUID id, String verificationSid) {
        FinalLog.timed("db", "auth.otp.markSent", () -> jdbc
                .sql("update auth_otp_request set outcome = 'SENT', verification_sid = :sid where id = :id")
                .param("sid", verificationSid).param("id", id)
                .update());
    }

    void markSendFailed(UUID id) {
        FinalLog.timed("db", "auth.otp.markSendFailed", () -> jdbc
                .sql("update auth_otp_request set outcome = 'SEND_FAILED' where id = :id")
                .param("id", id)
                .update());
    }

    Optional<String> findOutcome(UUID id) {
        return FinalLog.timed("db", "auth.otp.findOutcome", () -> jdbc
                .sql("select outcome from auth_otp_request where id = :id")
                .param("id", id)
                .query(String.class)
                .optional());
    }

    /** Counts one try before the code is checked; empty when the challenge cannot be used (any reason). */
    Optional<CountedTry> countTry(UUID id, String purpose, Instant now) {
        return FinalLog.timed("db", "auth.otp.countTry", () -> jdbc
                .sql("update auth_otp_request set attempts = attempts + 1 "
                        + "where id = :id and purpose = :purpose and outcome in ('SENT','TEST_CODE') "
                        + "and consumed_at is null and superseded_at is null "
                        + "and expires_at > :now and attempts < max_attempts "
                        + "returning phone_e164, first_name, last_name, outcome, attempts, max_attempts, guest_user_id")
                .param("id", id).param("purpose", purpose).param("now", Timestamp.from(now))
                .query((rs, n) -> new CountedTry(rs.getString("phone_e164"), rs.getString("first_name"),
                        rs.getString("last_name"), rs.getString("outcome"), rs.getInt("attempts"),
                        rs.getInt("max_attempts"), rs.getObject("guest_user_id", Long.class)))
                .optional());
    }

    /** Marks the challenge used; false when a parallel verify won or a newer code replaced it. */
    boolean consume(UUID id, Instant now) {
        int rows = FinalLog.timed("db", "auth.otp.consume", () -> jdbc
                .sql("update auth_otp_request set consumed_at = :now "
                        + "where id = :id and consumed_at is null and superseded_at is null")
                .param("now", Timestamp.from(now)).param("id", id)
                .update());
        return rows == 1;
    }

    void deleteOlderThan(Instant cutoff, int batch) {
        FinalLog.timed("db", "auth.otp.cleanup", () -> jdbc
                .sql("delete from auth_otp_request where id in "
                        + "(select id from auth_otp_request where created_at < :cutoff limit :batch)")
                .param("cutoff", Timestamp.from(cutoff)).param("batch", batch)
                .update());
    }
}
