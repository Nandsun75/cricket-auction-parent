package com.cricketauction.team.internal;

import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.team.OwnerStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** SQL for {@code team_team} (Spring JDBC, no JPA). */
@Repository
class TeamRepository {

    private static final String SELECT_COLUMNS =
            "id, auction_id, name, owner_user_id, owner_status, owner_responded_at, "
            + "logo_key, logo_content_type, spent, squad_size, version, created_at, updated_at";

    record DeleteResult(boolean deleted, String logoKey) {
    }

    record PurchaseResult(long spent, int squadSize) {
    }

    private final JdbcClient jdbc;

    TeamRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    int countByAuctionId(long auctionId) {
        return FinalLog.timed("db", "team.countByAuction", () -> jdbc
                .sql("SELECT count(*) FROM team_team WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .query(Integer.class)
                .single());
    }

    long insert(long auctionId, String name, long ownerUserId, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        FinalLog.timed("db", "team.insert", () -> jdbc
                .sql("INSERT INTO team_team("
                        + "auction_id, name, owner_user_id, owner_status, version, created_at, updated_at) "
                        + "VALUES (:auctionId, :name, :ownerUserId, 'PENDING', 0, :now, :now)")
                .param("auctionId", auctionId)
                .param("name", name)
                .param("ownerUserId", ownerUserId)
                .param("now", Timestamp.from(now))
                .update(keys, "id"));
        return keys.getKeyAs(Long.class);
    }

    Optional<TeamRow> findByIdAndAuctionId(long id, long auctionId) {
        return FinalLog.timed("db", "team.findById", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM team_team WHERE id = :id AND auction_id = :auctionId")
                .param("id", id)
                .param("auctionId", auctionId)
                .query(TeamRepository::mapRow)
                .optional());
    }

    List<TeamRow> findByAuctionIdOrderByIdAsc(long auctionId) {
        return FinalLog.timed("db", "team.listByAuction", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM team_team WHERE auction_id = :auctionId ORDER BY id ASC")
                .param("auctionId", auctionId)
                .query(TeamRepository::mapRow)
                .list());
    }

    Optional<TeamRow> findByAuctionIdAndOwnerUserId(long auctionId, long ownerUserId) {
        return FinalLog.timed("db", "team.findByOwner", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS
                        + " FROM team_team WHERE auction_id = :auctionId AND owner_user_id = :ownerUserId")
                .param("auctionId", auctionId)
                .param("ownerUserId", ownerUserId)
                .query(TeamRepository::mapRow)
                .optional());
    }

    List<TeamRow> findByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Set<Long> uniqueIds = ids.stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
        if (uniqueIds.isEmpty()) {
            return List.of();
        }
        return FinalLog.timed("db", "team.findByIds", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM team_team WHERE id IN (:ids)")
                .param("ids", uniqueIds)
                .query(TeamRepository::mapRow)
                .list());
    }

    boolean existsByAuctionIdAndOwnerUserId(long auctionId, long ownerUserId) {
        return FinalLog.timed("db", "team.existsByOwner", () -> jdbc
                .sql("SELECT EXISTS("
                        + "SELECT 1 FROM team_team WHERE auction_id = :auctionId AND owner_user_id = :ownerUserId)")
                .param("auctionId", auctionId)
                .param("ownerUserId", ownerUserId)
                .query(Boolean.class)
                .single());
    }

    boolean existsByAuctionIdAndOwnerUserIdExcludingTeam(long auctionId, long ownerUserId, long excludeTeamId) {
        return FinalLog.timed("db", "team.existsByOwner", () -> jdbc
                .sql("SELECT EXISTS(SELECT 1 FROM team_team "
                        + "WHERE auction_id = :auctionId AND owner_user_id = :ownerUserId AND id <> :excludeTeamId)")
                .param("auctionId", auctionId)
                .param("ownerUserId", ownerUserId)
                .param("excludeTeamId", excludeTeamId)
                .query(Boolean.class)
                .single());
    }

    boolean existsByAuctionIdAndNameIgnoreCase(long auctionId, String name) {
        return FinalLog.timed("db", "team.existsByName", () -> jdbc
                .sql("SELECT EXISTS("
                        + "SELECT 1 FROM team_team WHERE auction_id = :auctionId AND lower(name) = lower(:name))")
                .param("auctionId", auctionId)
                .param("name", name)
                .query(Boolean.class)
                .single());
    }

    boolean existsByAuctionIdAndNameIgnoreCaseExcludingTeam(long auctionId, String name, long excludeTeamId) {
        return FinalLog.timed("db", "team.existsByName", () -> jdbc
                .sql("SELECT EXISTS(SELECT 1 FROM team_team "
                        + "WHERE auction_id = :auctionId AND lower(name) = lower(:name) AND id <> :excludeTeamId)")
                .param("auctionId", auctionId)
                .param("name", name)
                .param("excludeTeamId", excludeTeamId)
                .query(Boolean.class)
                .single());
    }

    int update(long id, long auctionId, long expectedVersion, String name, long ownerUserId,
               OwnerStatus ownerStatus, Instant ownerRespondedAt, Instant now) {
        return FinalLog.timed("db", "team.update", () -> jdbc
                .sql("UPDATE team_team "
                        + "SET name = :name, owner_user_id = :ownerUserId, owner_status = :ownerStatus, "
                        + "owner_responded_at = :ownerRespondedAt, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND version = :version")
                .param("name", name)
                .param("ownerUserId", ownerUserId)
                .param("ownerStatus", ownerStatus.name())
                .param("ownerRespondedAt", ownerRespondedAt == null ? null : Timestamp.from(ownerRespondedAt))
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("auctionId", auctionId)
                .param("version", expectedVersion)
                .update());
    }

    /**
     * Guarded owner response (FEAT-017 design note): changes the row only while the caller still owns the team
     * and the answer differs, so an old owner can never overwrite a newly assigned owner's {@code PENDING}.
     */
    int updateOwnerResponse(long id, long auctionId, long ownerUserId, OwnerStatus newStatus, Instant now) {
        return FinalLog.timed("db", "team.updateOwnerResponse", () -> jdbc
                .sql("UPDATE team_team "
                        + "SET owner_status = :newStatus, owner_responded_at = :now, version = version + 1, "
                        + "updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND owner_user_id = :ownerUserId "
                        + "AND owner_status <> :newStatus")
                .param("newStatus", newStatus.name())
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("auctionId", auctionId)
                .param("ownerUserId", ownerUserId)
                .update());
    }

    /** Teams owned by a user across all auctions (FEAT-017 BR-8), in id order. */
    List<TeamRow> findByOwnerUserId(long ownerUserId) {
        return FinalLog.timed("db", "team.findByOwnerUser", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM team_team WHERE owner_user_id = :ownerUserId ORDER BY id ASC")
                .param("ownerUserId", ownerUserId)
                .query(TeamRepository::mapRow)
                .list());
    }

    int updateLogo(long id, long auctionId, String logoKey, String contentType, Instant now) {
        return FinalLog.timed("db", "team.updateLogo", () -> jdbc
                .sql("UPDATE team_team "
                        + "SET logo_key = :logoKey, logo_content_type = :contentType, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId")
                .param("logoKey", logoKey)
                .param("contentType", contentType)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("auctionId", auctionId)
                .update());
    }

    /**
     * Atomically debits {@code price} from a team's remaining purse and increments {@code squad_size}
     * and {@code version} when both budget and squad cap allow it (FEAT-006 BR-3).
     */
    Optional<PurchaseResult> recordPurchase(
            long auctionId,
            long teamId,
            long price,
            long budgetPerTeam,
            int maxPlayersPerTeam,
            Instant now) {
        return FinalLog.timed("db", "team.recordPurchase", () -> jdbc
                .sql("UPDATE team_team "
                        + "SET spent = spent + :price, squad_size = squad_size + 1, "
                        + "version = version + 1, updated_at = :now "
                        + "WHERE id = :teamId AND auction_id = :auctionId "
                        + "AND spent + :price <= :budget AND squad_size < :maxPlayers "
                        + "RETURNING spent, squad_size")
                .param("price", price)
                .param("now", Timestamp.from(now))
                .param("teamId", teamId)
                .param("auctionId", auctionId)
                .param("budget", budgetPerTeam)
                .param("maxPlayers", maxPlayersPerTeam)
                .query((rs, n) -> new PurchaseResult(rs.getLong("spent"), rs.getInt("squad_size")))
                .optional());
    }

    /**
     * Atomically gives back {@code price} to a team's purse and removes one player from {@code squad_size}
     * (FEAT-027 BR-7); empty when the team is missing or holds less than that.
     */
    Optional<PurchaseResult> refundPurchase(long auctionId, long teamId, long price, Instant now) {
        return FinalLog.timed("db", "team.refundPurchase", () -> jdbc
                .sql("UPDATE team_team "
                        + "SET spent = spent - :price, squad_size = squad_size - 1, "
                        + "version = version + 1, updated_at = :now "
                        + "WHERE id = :teamId AND auction_id = :auctionId "
                        + "AND spent >= :price AND squad_size >= 1 "
                        + "RETURNING spent, squad_size")
                .param("price", price)
                .param("now", Timestamp.from(now))
                .param("teamId", teamId)
                .param("auctionId", auctionId)
                .query((rs, n) -> new PurchaseResult(rs.getLong("spent"), rs.getInt("squad_size")))
                .optional());
    }

    /** The largest {@code spent} of the auction's teams, 0 without teams (FEAT-027 BR-9). */
    long highestSpend(long auctionId) {
        return FinalLog.timed("db", "team.highestSpend", () -> jdbc
                .sql("SELECT coalesce(max(spent), 0) FROM team_team WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .query(Long.class)
                .single());
    }

    /** Squad size of the team, or 0 when there is no such team in the auction (FEAT-027 BR-9). */
    int squadSize(long teamId, long auctionId) {
        return FinalLog.timed("db", "team.squadSize", () -> jdbc
                .sql("SELECT squad_size FROM team_team WHERE id = :teamId AND auction_id = :auctionId")
                .param("teamId", teamId)
                .param("auctionId", auctionId)
                .query(Integer.class)
                .optional()
                .orElse(0));
    }

    DeleteResult deleteByIdAndAuctionId(long id, long auctionId) {
        return FinalLog.timed("db", "team.delete", () -> jdbc
                .sql("DELETE FROM team_team WHERE id = :id AND auction_id = :auctionId RETURNING logo_key")
                .param("id", id)
                .param("auctionId", auctionId)
                .query((rs, n) -> new DeleteResult(true, rs.getString("logo_key")))
                .optional()
                .orElse(new DeleteResult(false, null)));
    }

    List<String> deleteByAuctionId(long auctionId) {
        return FinalLog.timed("db", "team.deleteByAuction", () -> {
            List<String> keys = new ArrayList<>();
            jdbc.sql("DELETE FROM team_team WHERE auction_id = :auctionId RETURNING logo_key")
                    .param("auctionId", auctionId)
                    .query((rs, n) -> rs.getString("logo_key"))
                    .list()
                    .forEach(k -> {
                        if (k != null) {
                            keys.add(k);
                        }
                    });
            return List.copyOf(keys);
        });
    }

    OwnerStatusCounts ownerStatusCounts(long auctionId) {
        return FinalLog.timed("db", "team.ownerStatusCounts", () -> jdbc
                .sql("SELECT "
                        + "count(*) FILTER (WHERE owner_status = 'ACCEPTED') AS accepted, "
                        + "count(*) FILTER (WHERE owner_status = 'PENDING') AS pending, "
                        + "count(*) FILTER (WHERE owner_status = 'REJECTED') AS rejected "
                        + "FROM team_team WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .query((rs, n) -> new OwnerStatusCounts(
                        rs.getInt("accepted"),
                        rs.getInt("pending"),
                        rs.getInt("rejected")))
                .single());
    }

    Map<Long, OwnerStatusCounts> ownerStatusCountsByAuction(Collection<Long> auctionIds) {
        if (auctionIds == null || auctionIds.isEmpty()) {
            return Map.of();
        }
        Set<Long> uniqueIds = auctionIds.stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }
        return FinalLog.timed("db", "team.ownerStatusCountsByAuction", () -> {
            Map<Long, OwnerStatusCounts> result = new HashMap<>();
            for (Long id : uniqueIds) {
                result.put(id, OwnerStatusCounts.ZERO);
            }
            jdbc.sql("SELECT auction_id, "
                    + "count(*) FILTER (WHERE owner_status = 'ACCEPTED') AS accepted, "
                    + "count(*) FILTER (WHERE owner_status = 'PENDING') AS pending, "
                    + "count(*) FILTER (WHERE owner_status = 'REJECTED') AS rejected "
                    + "FROM team_team WHERE auction_id IN (:auctionIds) GROUP BY auction_id")
                    .param("auctionIds", uniqueIds)
                    .query((rs, n) -> {
                        result.put(
                                rs.getLong("auction_id"),
                                new OwnerStatusCounts(
                                        rs.getInt("accepted"),
                                        rs.getInt("pending"),
                                        rs.getInt("rejected")));
                        return null;
                    })
                    .list();
            return Map.copyOf(result);
        });
    }

    private static TeamRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new TeamRow(
                rs.getLong("id"),
                rs.getLong("auction_id"),
                rs.getString("name"),
                rs.getLong("owner_user_id"),
                OwnerStatus.valueOf(rs.getString("owner_status")),
                nullableInstant(rs.getTimestamp("owner_responded_at")),
                rs.getString("logo_key"),
                rs.getString("logo_content_type"),
                rs.getLong("spent"),
                rs.getInt("squad_size"),
                rs.getLong("version"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static Instant nullableInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
