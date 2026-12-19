package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.common.logging.FinalLog;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** SQL for {@code auction_auction} and {@code auction_bid_slab} (Spring JDBC, no JPA). */
@Repository
class AuctionRepository {

    static final String ONE_LIVE_PER_OWNER_INDEX = "auction_one_live_per_owner";

    private static final String SELECT_COLUMNS =
            "id, owner_user_id, name, public_id, scheduled_start_at, started_at, completed_at, status, "
            + "budget_per_team, min_players_per_team, max_players_per_team, min_bid, bid_increment, "
            + "version, created_at, updated_at, max_retained_per_team, image_key";

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    AuctionRepository(JdbcClient jdbc, NamedParameterJdbcTemplate namedJdbc) {
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
    }

    long insert(long ownerUserId, String publicId, AuctionValidator.ValidAuction auction, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        FinalLog.timed("db", "auction.insert", () -> jdbc
                .sql("INSERT INTO auction_auction(owner_user_id, name, public_id, scheduled_start_at, status, "
                        + "budget_per_team, min_players_per_team, max_players_per_team, min_bid, bid_increment, "
                        + "max_retained_per_team, version, created_at, updated_at) "
                        + "VALUES (:ownerUserId, :name, :publicId, :scheduledStartAt, 'DRAFT', "
                        + ":budgetPerTeam, :minPlayers, :maxPlayers, :minBid, :bidIncrement, :maxRetained, 0, :now, :now)")
                .param("ownerUserId", ownerUserId)
                .param("name", auction.name())
                .param("publicId", publicId)
                .param("scheduledStartAt", Timestamp.from(auction.scheduledStartAt()))
                .param("budgetPerTeam", auction.budgetPerTeam())
                .param("minPlayers", auction.minPlayersPerTeam())
                .param("maxPlayers", auction.maxPlayersPerTeam())
                .param("minBid", auction.minBid())
                .param("bidIncrement", auction.bidIncrement())
                .param("maxRetained", auction.maxRetainedPerTeam(), Types.INTEGER)
                .param("now", Timestamp.from(now))
                .update(keys, "id"));
        return keys.getKeyAs(Long.class);
    }

    Optional<AuctionRow> findByPublicId(String publicId) {
        if (!PublicIdGenerator.isValidFormat(publicId)) {
            return Optional.empty();
        }
        return FinalLog.timed("db", "auction.findByPublicId", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM auction_auction WHERE public_id = :publicId")
                .param("publicId", publicId)
                .query(AuctionRepository::mapRow)
                .optional());
    }

    Optional<AuctionRow> findByPublicIdForShare(String publicId) {
        if (!PublicIdGenerator.isValidFormat(publicId)) {
            return Optional.empty();
        }
        return FinalLog.timed("db", "auction.lockForChange", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM auction_auction WHERE public_id = :publicId FOR SHARE")
                .param("publicId", publicId)
                .query(AuctionRepository::mapRow)
                .optional());
    }

    Optional<AuctionRow> findByPublicIdForUpdate(String publicId) {
        if (!PublicIdGenerator.isValidFormat(publicId)) {
            return Optional.empty();
        }
        return FinalLog.timed("db", "auction.lockForUpdate", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM auction_auction WHERE public_id = :publicId FOR UPDATE")
                .param("publicId", publicId)
                .query(AuctionRepository::mapRow)
                .optional());
    }

    /** Start's exclusive row lock (FEAT-008 BR-9, ADR-0015, ADR-0018). */
    Optional<AuctionRow> lockForStart(String publicId) {
        if (!PublicIdGenerator.isValidFormat(publicId)) {
            return Optional.empty();
        }
        return FinalLog.timed("db", "auction.lockForStart", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM auction_auction WHERE public_id = :publicId FOR UPDATE")
                .param("publicId", publicId)
                .query(AuctionRepository::mapRow)
                .optional());
    }

    /** Complete's exclusive row lock (FEAT-010 BR-10, ADR-0015). */
    Optional<AuctionRow> lockForComplete(String publicId) {
        if (!PublicIdGenerator.isValidFormat(publicId)) {
            return Optional.empty();
        }
        return FinalLog.timed("db", "auction.lockForComplete", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM auction_auction WHERE public_id = :publicId FOR UPDATE")
                .param("publicId", publicId)
                .query(AuctionRepository::mapRow)
                .optional());
    }

    /** Transitions a LIVE auction to COMPLETED (FEAT-010 BR-4). */
    void markCompleted(long id, Instant completedAt) {
        int updated = FinalLog.timed("db", "auction.markCompleted", () -> jdbc
                .sql("UPDATE auction_auction "
                        + "SET status = 'COMPLETED', completed_at = :completedAt, version = version + 1, "
                        + "updated_at = :completedAt "
                        + "WHERE id = :id AND status = 'LIVE'")
                .param("completedAt", Timestamp.from(completedAt))
                .param("id", id)
                .update());
        if (updated != 1) {
            throw new IllegalStateException("auction " + id + " is not LIVE under its Complete lock");
        }
    }

    /**
     * Serializes the guest one-auction check of one owner across pods until the transaction ends (FEAT-029 BR-3),
     * so two concurrent creates of one guest cannot both pass it.
     */
    void lockOwnerForCreate(long ownerUserId) {
        FinalLog.timed("db", "auction.lockOwnerForCreate", () -> jdbc
                .sql("SELECT count(*) FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) t")
                .param("key", "auction-owner-create:" + ownerUserId)
                .query(Long.class).single());
    }

    /** Auctions of the owner that are not COMPLETED (DRAFT or LIVE), FEAT-029 BR-3. */
    int countNotCompletedByOwner(long ownerUserId) {
        return FinalLog.timed("db", "auction.countNotCompletedByOwner", () -> jdbc
                .sql("SELECT count(*) FROM auction_auction WHERE owner_user_id = :owner AND status <> 'COMPLETED'")
                .param("owner", ownerUserId)
                .query(Integer.class).single());
    }

    /** The owners among {@code userIds} with at least one auction in any status (FEAT-029 BR-6). */
    Set<Long> findOwnersAmong(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Set.of();
        }
        return FinalLog.timed("db", "auction.findOwnersAmong", () -> Set.copyOf(jdbc
                .sql("SELECT DISTINCT owner_user_id FROM auction_auction WHERE owner_user_id IN (:ids)")
                .param("ids", Set.copyOf(userIds))
                .query(Long.class).list()));
    }

    /** Gives every auction of {@code fromUserId} to {@code toUserId} (FEAT-030 BR-3, guest merge). */
    int reassignOwner(long fromUserId, long toUserId) {
        return FinalLog.timed("db", "auction.reassignOwner", () -> jdbc
                .sql("UPDATE auction_auction SET owner_user_id = :to WHERE owner_user_id = :from")
                .param("from", fromUserId).param("to", toUserId)
                .update());
    }

    /** The owner's LIVE auction, if any (FEAT-008 BR-2a, ADR-0018 step 2). */
    Optional<String> findLivePublicIdByOwner(long ownerUserId) {
        return FinalLog.timed("db", "auction.findLiveByOwner", () -> jdbc
                .sql("SELECT public_id FROM auction_auction WHERE owner_user_id = :owner AND status = 'LIVE' LIMIT 1")
                .param("owner", ownerUserId)
                .query(String.class)
                .optional());
    }

    /**
     * Sets a DRAFT auction LIVE (FEAT-008 BR-6). The {@code UPDATE} runs under a savepoint so that a violation
     * of {@code auction_one_live_per_owner} (a concurrent Start of another auction of the same owner, ADR-0018
     * step 4) leaves the transaction usable: the caller can then read the LIVE auction's id.
     *
     * @return {@code false} when the owner already has a LIVE auction
     */
    boolean markLive(long id, Instant startedAt) {
        return FinalLog.timed("db", "auction.markLive", () -> {
            jdbc.sql("SAVEPOINT auction_start").update();
            try {
                int updated = jdbc.sql("UPDATE auction_auction "
                                + "SET status = 'LIVE', started_at = :startedAt, version = version + 1, "
                                + "updated_at = :startedAt "
                                + "WHERE id = :id AND status = 'DRAFT'")
                        .param("startedAt", Timestamp.from(startedAt))
                        .param("id", id)
                        .update();
                jdbc.sql("RELEASE SAVEPOINT auction_start").update();
                if (updated != 1) {
                    throw new IllegalStateException("auction " + id + " is not DRAFT under its Start lock");
                }
                return true;
            } catch (DuplicateKeyException e) {
                if (!isOneLivePerOwner(e)) {
                    throw e;
                }
                jdbc.sql("ROLLBACK TO SAVEPOINT auction_start").update();
                return false;
            }
        });
    }

    private static boolean isOneLivePerOwner(DuplicateKeyException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && message.contains(ONE_LIVE_PER_OWNER_INDEX)) {
                return true;
            }
        }
        return false;
    }

    Optional<AuctionRow> findById(long id) {
        return FinalLog.timed("db", "auction.findById", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM auction_auction WHERE id = :id")
                .param("id", id)
                .query(AuctionRepository::mapRow)
                .optional());
    }

    Map<Long, AuctionStatus> findStatusesByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<Long> idList = List.copyOf(ids);
        return FinalLog.timed("db", "auction.findStatusesByIds", () -> {
            Map<Long, AuctionStatus> result = new HashMap<>();
            jdbc.sql("SELECT id, status FROM auction_auction WHERE id IN (:ids)")
                    .param("ids", idList)
                    .query((rs, n) -> {
                        result.put(rs.getLong("id"), AuctionStatus.valueOf(rs.getString("status")));
                        return null;
                    }).list();
            return Map.copyOf(result);
        });
    }

    Map<Long, String> findPublicIdsByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<Long> idList = List.copyOf(ids);
        return FinalLog.timed("db", "auction.findPublicIdsByIds", () -> {
            Map<Long, String> result = new HashMap<>();
            jdbc.sql("SELECT id, public_id FROM auction_auction WHERE id IN (:ids)")
                    .param("ids", idList)
                    .query((rs, n) -> {
                        result.put(rs.getLong("id"), rs.getString("public_id"));
                        return null;
                    }).list();
            return Map.copyOf(result);
        });
    }

    int updateDraft(long id, long expectedVersion, AuctionValidator.ValidAuction auction, Instant now) {
        return FinalLog.timed("db", "auction.updateDraft", () -> jdbc
                .sql("UPDATE auction_auction "
                        + "SET name = :name, scheduled_start_at = :scheduledStartAt, "
                        + "budget_per_team = :budgetPerTeam, min_players_per_team = :minPlayers, "
                        + "max_players_per_team = :maxPlayers, min_bid = :minBid, bid_increment = :bidIncrement, "
                        + "max_retained_per_team = :maxRetained, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND version = :version AND status = 'DRAFT'")
                .param("name", auction.name())
                .param("scheduledStartAt", Timestamp.from(auction.scheduledStartAt()))
                .param("budgetPerTeam", auction.budgetPerTeam())
                .param("minPlayers", auction.minPlayersPerTeam())
                .param("maxPlayers", auction.maxPlayersPerTeam())
                .param("minBid", auction.minBid())
                .param("bidIncrement", auction.bidIncrement())
                .param("maxRetained", auction.maxRetainedPerTeam(), Types.INTEGER)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("version", expectedVersion)
                .update());
    }

    void deleteById(long id) {
        FinalLog.timed("db", "auction.delete", () -> jdbc
                .sql("DELETE FROM auction_auction WHERE id = :id")
                .param("id", id)
                .update());
    }

    /** Sets the image; the row version is untouched so a concurrent settings edit does not conflict (FEAT-025). */
    int updateImage(long id, String imageKey, String contentType, Instant now) {
        return FinalLog.timed("db", "auction.updateImage", () -> jdbc
                .sql("UPDATE auction_auction "
                        + "SET image_key = :imageKey, image_content_type = :contentType, updated_at = :now "
                        + "WHERE id = :id")
                .param("imageKey", imageKey)
                .param("contentType", contentType)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .update());
    }

    Optional<String> findImageKey(long id) {
        return FinalLog.timed("db", "auction.findImageKey", () -> jdbc
                .sql("SELECT image_key FROM auction_auction WHERE id = :id AND image_key IS NOT NULL")
                .param("id", id)
                .query(String.class)
                .optional());
    }

    Optional<ImageRef> findImage(String publicId) {
        if (!PublicIdGenerator.isValidFormat(publicId)) {
            return Optional.empty();
        }
        return FinalLog.timed("db", "auction.findImage", () -> jdbc
                .sql("SELECT image_key FROM auction_auction WHERE public_id = :publicId")
                .param("publicId", publicId)
                .query((rs, n) -> new ImageRef(rs.getString("image_key")))
                .optional());
    }

    /** The auction's current image key, {@code null} when it has none. */
    record ImageRef(String key) {
    }

    List<BidSlab> findSlabs(long auctionId) {
        return FinalLog.timed("db", "auction.findSlabs", () -> jdbc
                .sql("SELECT from_amount, increment FROM auction_bid_slab "
                        + "WHERE auction_id = :auctionId ORDER BY from_amount ASC")
                .param("auctionId", auctionId)
                .query((rs, n) -> new BidSlab(rs.getLong("from_amount"), rs.getLong("increment")))
                .list());
    }

    void replaceSlabs(long auctionId, List<BidSlab> slabs) {
        FinalLog.timed("db", "auction.deleteSlabs", () -> jdbc
                .sql("DELETE FROM auction_bid_slab WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .update());
        insertSlabs(auctionId, slabs);
    }

    void insertSlabs(long auctionId, List<BidSlab> slabs) {
        if (slabs == null || slabs.isEmpty()) {
            return;
        }
        SqlParameterSource[] batch = slabs.stream()
                .map(s -> new MapSqlParameterSource()
                        .addValue("auctionId", auctionId)
                        .addValue("fromAmount", s.fromAmount())
                        .addValue("increment", s.increment()))
                .toArray(SqlParameterSource[]::new);
        FinalLog.timed("db", "auction.insertSlabs", () -> namedJdbc.batchUpdate(
                "INSERT INTO auction_bid_slab(auction_id, from_amount, increment) "
                        + "VALUES (:auctionId, :fromAmount, :increment)",
                batch));
    }

    List<AuctionRow> findPage(long ownerUserId, boolean includeOwned, Collection<Long> participantIds,
                              Set<AuctionStatus> statuses, int limit, long offset) {
        WhereSpec where = buildWhere(ownerUserId, includeOwned, participantIds, statuses);
        if (where == null) {
            return List.of();
        }
        String sql = "SELECT " + SELECT_COLUMNS + " FROM auction_auction " + where.clause()
                + " ORDER BY CASE status WHEN 'LIVE' THEN 0 WHEN 'DRAFT' THEN 1 ELSE 2 END, "
                + "CASE WHEN status = 'LIVE' THEN started_at END ASC, "
                + "CASE WHEN status = 'DRAFT' THEN scheduled_start_at END ASC, "
                + "CASE WHEN status = 'COMPLETED' THEN completed_at END DESC, "
                + "id ASC "
                + "LIMIT :limit OFFSET :offset";
        return FinalLog.timed("db", "auction.listPage", () -> {
            JdbcClient.StatementSpec spec = jdbc.sql(sql);
            for (Map.Entry<String, Object> entry : where.params().entrySet()) {
                spec = spec.param(entry.getKey(), entry.getValue());
            }
            return spec.param("limit", limit).param("offset", offset)
                    .query(AuctionRepository::mapRow)
                    .list();
        });
    }

    long countMatching(long ownerUserId, boolean includeOwned, Collection<Long> participantIds,
                       Set<AuctionStatus> statuses) {
        WhereSpec where = buildWhere(ownerUserId, includeOwned, participantIds, statuses);
        if (where == null) {
            return 0L;
        }
        String sql = "SELECT count(*) FROM auction_auction " + where.clause();
        return FinalLog.timed("db", "auction.listCount", () -> {
            JdbcClient.StatementSpec spec = jdbc.sql(sql);
            for (Map.Entry<String, Object> entry : where.params().entrySet()) {
                spec = spec.param(entry.getKey(), entry.getValue());
            }
            return spec.query(Long.class).single();
        });
    }

    private record WhereSpec(String clause, Map<String, Object> params) {
    }

    private static WhereSpec buildWhere(long ownerUserId, boolean includeOwned, Collection<Long> participantIds,
                                        Set<AuctionStatus> statuses) {
        boolean hasParticipants = participantIds != null && !participantIds.isEmpty();
        if (!includeOwned && !hasParticipants) {
            return null;
        }
        Map<String, Object> params = new HashMap<>();
        StringBuilder sb = new StringBuilder("WHERE ");
        if (includeOwned && hasParticipants) {
            sb.append("(owner_user_id = :ownerUserId OR id IN (:participantIds))");
            params.put("ownerUserId", ownerUserId);
            params.put("participantIds", List.copyOf(participantIds));
        } else if (includeOwned) {
            sb.append("owner_user_id = :ownerUserId");
            params.put("ownerUserId", ownerUserId);
        } else {
            sb.append("id IN (:participantIds)");
            params.put("participantIds", List.copyOf(participantIds));
        }
        if (statuses != null && !statuses.isEmpty()) {
            sb.append(" AND status IN (:statuses)");
            params.put("statuses", statuses.stream().map(Enum::name).toList());
        }
        return new WhereSpec(sb.toString(), params);
    }

    private static AuctionRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new AuctionRow(
                rs.getLong("id"),
                rs.getLong("owner_user_id"),
                rs.getString("name"),
                rs.getString("public_id"),
                rs.getTimestamp("scheduled_start_at").toInstant(),
                nullableInstant(rs.getTimestamp("started_at")),
                nullableInstant(rs.getTimestamp("completed_at")),
                AuctionStatus.valueOf(rs.getString("status")),
                rs.getLong("budget_per_team"),
                rs.getInt("min_players_per_team"),
                rs.getInt("max_players_per_team"),
                rs.getLong("min_bid"),
                rs.getLong("bid_increment"),
                rs.getLong("version"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getObject("max_retained_per_team", Integer.class),
                rs.getString("image_key"));
    }

    private static Instant nullableInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
