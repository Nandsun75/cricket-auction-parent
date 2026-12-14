package com.cricketauction.player.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** {@code player_bulk_job} and the phone look-ups of the bulk import (FEAT-005). */
@Repository
class BulkJobRepository {

    enum Status { RUNNING, COMPLETED, FAILED }

    /** A stored job; {@code errorsJson} is the raw {@code errors} jsonb array. */
    record JobRow(
            long id,
            long auctionId,
            Status status,
            String fileName,
            int totalRows,
            int importedRows,
            int failedRows,
            String errorsJson,
            Instant createdAt,
            Instant heartbeatAt,
            Instant finishedAt) {
    }

    private final JdbcClient jdbc;

    BulkJobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long insertRunning(long auctionId, String fileName, int totalRows, int failedRows, String errorsJson,
                       Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        FinalLog.timed("db", "bulk-job.insert", () -> jdbc
                .sql("INSERT INTO player_bulk_job(auction_id, status, file_name, total_rows, imported_rows, "
                        + "failed_rows, errors, created_at, heartbeat_at) "
                        + "VALUES (:auctionId, 'RUNNING', :fileName, :totalRows, 0, :failedRows, "
                        + "CAST(:errors AS jsonb), :now, :now)")
                .param("auctionId", auctionId)
                .param("fileName", fileName, Types.VARCHAR)
                .param("totalRows", totalRows)
                .param("failedRows", failedRows)
                .param("errors", errorsJson)
                .param("now", Timestamp.from(now))
                .update(keys, "id"));
        return keys.getKeyAs(Long.class);
    }

    Optional<JobRow> findById(long jobId) {
        return jdbc.sql("SELECT * FROM player_bulk_job WHERE id = :id")
                .param("id", jobId)
                .query(BulkJobRepository::mapRow)
                .optional();
    }

    /** True when the auction has a RUNNING job whose heartbeat is newer than {@code staleBefore}. */
    boolean hasLiveRunning(long auctionId, Instant staleBefore) {
        return FinalLog.timed("db", "bulk-job.running", () -> jdbc
                .sql("SELECT EXISTS (SELECT 1 FROM player_bulk_job WHERE auction_id = :auctionId "
                        + "AND status = 'RUNNING' AND heartbeat_at >= :staleBefore)")
                .param("auctionId", auctionId)
                .param("staleBefore", Timestamp.from(staleBefore))
                .query(Boolean.class)
                .single());
    }

    /** Marks RUNNING jobs with a heartbeat older than {@code staleBefore} FAILED (one auction, or all if null). */
    int failStale(Long auctionId, Instant staleBefore, Instant now) {
        return jdbc.sql("UPDATE player_bulk_job SET status = 'FAILED', finished_at = :now "
                        + "WHERE status = 'RUNNING' AND heartbeat_at < :staleBefore "
                        + "AND (CAST(:auctionId AS bigint) IS NULL OR auction_id = :auctionId)")
                .param("now", Timestamp.from(now))
                .param("staleBefore", Timestamp.from(staleBefore))
                .param("auctionId", auctionId, Types.BIGINT)
                .update();
    }

    /** Adds one batch's outcome and refreshes the heartbeat; returns 0 if the job is no longer RUNNING. */
    int recordBatch(long jobId, int imported, int failed, String errorsJson, Instant now) {
        return jdbc.sql("UPDATE player_bulk_job SET imported_rows = imported_rows + :imported, "
                        + "failed_rows = failed_rows + :failed, errors = errors || CAST(:errors AS jsonb), "
                        + "heartbeat_at = :now WHERE id = :id AND status = 'RUNNING'")
                .param("imported", imported)
                .param("failed", failed)
                .param("errors", errorsJson)
                .param("now", Timestamp.from(now))
                .param("id", jobId)
                .update();
    }

    int finish(long jobId, Status status, Instant now) {
        return jdbc.sql("UPDATE player_bulk_job SET status = :status, finished_at = :now, heartbeat_at = :now "
                        + "WHERE id = :id AND status = 'RUNNING'")
                .param("status", status.name())
                .param("now", Timestamp.from(now))
                .param("id", jobId)
                .update();
    }

    void deleteAllByAuction(long auctionId) {
        jdbc.sql("DELETE FROM player_bulk_job WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .update();
    }

    /** The given phones already used by a player of the auction. */
    Set<String> findUsedPhones(long auctionId, Collection<String> phones) {
        if (phones.isEmpty()) {
            return Set.of();
        }
        List<String> used = jdbc.sql("SELECT phone FROM player_player WHERE auction_id = :auctionId "
                        + "AND phone IN (:phones)")
                .param("auctionId", auctionId)
                .param("phones", phones)
                .query(String.class)
                .list();
        return Set.copyOf(used);
    }

    private static JobRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        Timestamp finished = rs.getTimestamp("finished_at");
        return new JobRow(
                rs.getLong("id"),
                rs.getLong("auction_id"),
                Status.valueOf(rs.getString("status")),
                rs.getString("file_name"),
                rs.getInt("total_rows"),
                rs.getInt("imported_rows"),
                rs.getInt("failed_rows"),
                rs.getString("errors"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("heartbeat_at").toInstant(),
                finished == null ? null : finished.toInstant());
    }
}
