package com.cricketauction.player.internal;

import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.player.PlayerStatusCounts;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** SQL for {@code player_player} (Spring JDBC, no JPA). */
@Repository
class PlayerRepository {

    private static final String SELECT_COLUMNS =
            "id, auction_id, first_name, last_name, role, phone, base_price, status, "
            + "photo_key, photo_content_type, sold_price, sold_team_id, sold_at, version, created_at, updated_at, "
            + "retained, captaincy";

    record DeleteResult(boolean deleted, String photoKey) {
    }

    private final JdbcClient jdbc;

    PlayerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    int countByAuction(long auctionId) {
        return FinalLog.timed("db", "player.countByAuction", () -> jdbc
                .sql("SELECT count(*) FROM player_player WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .query(Integer.class)
                .single());
    }

    /** Players sold in a lot, the MVP list's total; retained players are left out (FEAT-027 BR-10). */
    long countSoldByAuction(long auctionId) {
        return FinalLog.timed("db", "player.countSoldByAuction", () -> jdbc
                .sql("SELECT count(*) FROM player_player "
                        + "WHERE auction_id = :auctionId AND status = 'SOLD' AND NOT retained")
                .param("auctionId", auctionId)
                .query(Long.class)
                .single());
    }

    /** Sold players ranked by price; retained players are left out of the MVP (FEAT-027 BR-10). */
    List<PlayerRow> findMvpPage(long auctionId, int size, long offset) {
        return FinalLog.timed("db", "player.findMvpPage", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM player_player "
                        + "WHERE auction_id = :auctionId AND status = 'SOLD' AND NOT retained "
                        + "ORDER BY sold_price DESC, sold_at ASC, id ASC "
                        + "LIMIT :limit OFFSET :offset")
                .param("auctionId", auctionId)
                .param("limit", size)
                .param("offset", offset)
                .query(PlayerRepository::mapRow)
                .list());
    }

    List<PlayerRow> findPlayersPage(long auctionId, int size, long offset) {
        return FinalLog.timed("db", "player.findPlayersPage", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM player_player "
                        + "WHERE auction_id = :auctionId "
                        + "ORDER BY id ASC "
                        + "LIMIT :limit OFFSET :offset")
                .param("auctionId", auctionId)
                .param("limit", size)
                .param("offset", offset)
                .query(PlayerRepository::mapRow)
                .list());
    }

    int countAvailable(long auctionId) {
        return FinalLog.timed("db", "player.countAvailable", () -> jdbc
                .sql("SELECT count(*) FROM player_player WHERE auction_id = :auctionId AND status <> 'SOLD'")
                .param("auctionId", auctionId)
                .query(Integer.class)
                .single());
    }

    int countStatusAvailable(long auctionId) {
        return FinalLog.timed("db", "player.countStatusAvailable", () -> jdbc
                .sql("SELECT count(*) FROM player_player WHERE auction_id = :auctionId AND status = 'AVAILABLE'")
                .param("auctionId", auctionId)
                .query(Integer.class)
                .single());
    }

    Map<Long, Integer> countAvailableByAuction(Collection<Long> auctionIds) {
        if (auctionIds == null || auctionIds.isEmpty()) {
            return Map.of();
        }
        List<Long> idList = List.copyOf(auctionIds);
        return FinalLog.timed("db", "player.countAvailableByAuction", () -> {
            Map<Long, Integer> counts = new HashMap<>();
            for (Long id : idList) {
                counts.put(id, 0);
            }
            jdbc.sql("SELECT auction_id, count(*) AS cnt FROM player_player "
                            + "WHERE auction_id IN (:ids) AND status <> 'SOLD' GROUP BY auction_id")
                    .param("ids", idList)
                    .query((rs, n) -> {
                        counts.put(rs.getLong("auction_id"), rs.getInt("cnt"));
                        return null;
                    }).list();
            return Map.copyOf(counts);
        });
    }

    /** Retained players of the auction (FEAT-027 BR-8). */
    int countRetained(long auctionId) {
        return FinalLog.timed("db", "player.countRetained", () -> jdbc
                .sql("SELECT count(*) FROM player_player WHERE auction_id = :auctionId AND retained")
                .param("auctionId", auctionId)
                .query(Integer.class)
                .single());
    }

    /** Retained players per auction; every requested id is present, 0 when none (FEAT-027 BR-8). */
    Map<Long, Integer> countRetainedByAuction(Collection<Long> auctionIds) {
        if (auctionIds == null || auctionIds.isEmpty()) {
            return Map.of();
        }
        List<Long> idList = List.copyOf(auctionIds);
        return FinalLog.timed("db", "player.countRetainedByAuction", () -> {
            Map<Long, Integer> counts = new HashMap<>();
            for (Long id : idList) {
                counts.put(id, 0);
            }
            jdbc.sql("SELECT auction_id, count(*) AS cnt FROM player_player "
                            + "WHERE auction_id IN (:ids) AND retained GROUP BY auction_id")
                    .param("ids", idList)
                    .query((rs, n) -> {
                        counts.put(rs.getLong("auction_id"), rs.getInt("cnt"));
                        return null;
                    }).list();
            return Map.copyOf(counts);
        });
    }

    /** Retained players of one team (FEAT-027 BR-5). */
    int countRetainedByTeam(long auctionId, long teamId) {
        return FinalLog.timed("db", "player.countRetainedByTeam", () -> jdbc
                .sql("SELECT count(*) FROM player_player "
                        + "WHERE auction_id = :auctionId AND sold_team_id = :teamId AND retained")
                .param("auctionId", auctionId)
                .param("teamId", teamId)
                .query(Integer.class)
                .single());
    }

    /** The most players any one team of the auction has retained, 0 if none (FEAT-027 BR-9). */
    int highestRetainedCountPerTeam(long auctionId) {
        return FinalLog.timed("db", "player.highestRetainedPerTeam", () -> jdbc
                .sql("SELECT coalesce(max(cnt), 0) FROM ("
                        + "SELECT count(*) AS cnt FROM player_player "
                        + "WHERE auction_id = :auctionId AND retained GROUP BY sold_team_id) per_team")
                .param("auctionId", auctionId)
                .query(Integer.class)
                .single());
    }

    /** AVAILABLE -> SOLD to {@code teamId} at {@code price}, marked retained (FEAT-027 BR-6); 0 rows if not AVAILABLE. */
    int retain(long auctionId, long playerId, long teamId, long price, Instant now) {
        return FinalLog.timed("db", "player.retain", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'SOLD', retained = true, captaincy = NULL, sold_price = :price, "
                        + "sold_team_id = :teamId, sold_at = :now, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'AVAILABLE'")
                .param("price", price)
                .param("teamId", teamId)
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .update());
    }

    /** New price of a player retained by {@code teamId} (FEAT-027 BR-7); 0 rows if it is not one. */
    int changeRetainedPrice(long auctionId, long playerId, long teamId, long price, Instant now) {
        return FinalLog.timed("db", "player.changeRetainedPrice", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET sold_price = :price, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND sold_team_id = :teamId AND retained")
                .param("price", price)
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .param("teamId", teamId)
                .update());
    }

    /** Id of the player of {@code teamId} holding {@code captaincy}, if any (FEAT-028 BR-3). */
    Optional<Long> findCaptaincyHolder(long auctionId, long teamId, Captaincy captaincy) {
        return FinalLog.timed("db", "player.findCaptaincyHolder", () -> jdbc
                .sql("SELECT id FROM player_player "
                        + "WHERE auction_id = :auctionId AND sold_team_id = :teamId AND captaincy = :captaincy")
                .param("auctionId", auctionId)
                .param("teamId", teamId)
                .param("captaincy", captaincy.name())
                .query(Long.class)
                .optional());
    }

    /** Sets or clears ({@code null}) the captaincy of a player retained by {@code teamId} (FEAT-028 BR-2). */
    int setCaptaincy(long auctionId, long playerId, long teamId, Captaincy captaincy, Instant now) {
        return FinalLog.timed("db", "player.setCaptaincy", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET captaincy = :captaincy, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND sold_team_id = :teamId AND retained")
                .param("captaincy", captaincy == null ? null : captaincy.name(), Types.VARCHAR)
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .param("teamId", teamId)
                .update());
    }

    /** A player retained by {@code teamId} becomes AVAILABLE again (FEAT-027 BR-7); 0 rows if it is not one. */
    int release(long auctionId, long playerId, long teamId, Instant now) {
        return FinalLog.timed("db", "player.release", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'AVAILABLE', retained = false, captaincy = NULL, sold_price = NULL, "
                        + "sold_team_id = NULL, sold_at = NULL, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND sold_team_id = :teamId AND retained")
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .param("teamId", teamId)
                .update());
    }

    boolean hasInBidding(long auctionId) {
        return FinalLog.timed("db", "player.hasInBidding", () -> jdbc
                .sql("SELECT EXISTS(SELECT 1 FROM player_player WHERE auction_id = :auctionId AND status = 'IN_BIDDING')")
                .param("auctionId", auctionId)
                .query(Boolean.class)
                .single());
    }

    PlayerCountProvider.BasePriceViolations basePriceViolations(long auctionId, long minBid, long budgetPerTeam) {
        return FinalLog.timed("db", "player.basePriceViolations", () -> jdbc
                .sql("SELECT "
                        + "count(*) FILTER (WHERE base_price IS NOT NULL AND base_price < :minBid) AS below_min_bid, "
                        + "count(*) FILTER (WHERE base_price IS NOT NULL AND base_price > :budget) AS above_budget "
                        + "FROM player_player WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .param("minBid", minBid)
                .param("budget", budgetPerTeam)
                .query((rs, n) -> new PlayerCountProvider.BasePriceViolations(
                        rs.getInt("below_min_bid"),
                        rs.getInt("above_budget")))
                .single());
    }

    long insert(long auctionId, PlayerValidator.ValidPlayer player, Long userId, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        FinalLog.timed("db", "player.insert", () -> jdbc
                .sql("INSERT INTO player_player(auction_id, first_name, last_name, role, phone, base_price, "
                        + "user_id, status, version, created_at, updated_at) "
                        + "VALUES (:auctionId, :firstName, :lastName, :role, :phone, :basePrice, "
                        + ":userId, 'AVAILABLE', 0, :now, :now)")
                .param("auctionId", auctionId)
                .param("firstName", player.firstName())
                .param("lastName", player.lastName(), Types.VARCHAR)
                .param("role", player.role().name())
                .param("phone", player.phone(), Types.VARCHAR)
                .param("basePrice", player.basePrice(), Types.BIGINT)
                .param("userId", userId, Types.BIGINT)
                .param("now", Timestamp.from(now))
                .update(keys, "id"));
        return keys.getKeyAs(Long.class);
    }

    Optional<PlayerRow> findByAuctionAndId(long auctionId, long playerId) {
        return FinalLog.timed("db", "player.findById", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS + " FROM player_player WHERE id = :id AND auction_id = :auctionId")
                .param("id", playerId)
                .param("auctionId", auctionId)
                .query(PlayerRepository::mapRow)
                .optional());
    }

    List<PlayerRow> findAll(long auctionId, Set<PlayerStatus> statuses, Long soldTeamId) {
        StringBuilder sql = new StringBuilder("SELECT ").append(SELECT_COLUMNS)
                .append(" FROM player_player WHERE auction_id = :auctionId");
        Map<String, Object> params = new HashMap<>();
        params.put("auctionId", auctionId);

        if (statuses != null && !statuses.isEmpty()) {
            sql.append(" AND status IN (:statuses)");
            params.put("statuses", statuses.stream().map(Enum::name).toList());
        }
        if (soldTeamId != null) {
            sql.append(" AND sold_team_id = :soldTeamId");
            params.put("soldTeamId", soldTeamId);
        }
        sql.append(" ORDER BY id ASC");

        return FinalLog.timed("db", "player.findAll", () -> {
            JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
            for (Map.Entry<String, Object> entry : params.entrySet()) {
                spec = spec.param(entry.getKey(), entry.getValue());
            }
            return spec.query(PlayerRepository::mapRow).list();
        });
    }

    int updateAvailable(long auctionId, long playerId, long expectedVersion,
                        PlayerValidator.ValidPlayer player, Long userId, Instant now) {
        return FinalLog.timed("db", "player.update", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET first_name = :firstName, last_name = :lastName, role = :role, "
                        + "phone = :phone, base_price = :basePrice, user_id = :userId, "
                        + "version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'AVAILABLE' AND version = :version")
                .param("firstName", player.firstName())
                .param("lastName", player.lastName(), Types.VARCHAR)
                .param("role", player.role().name())
                .param("phone", player.phone(), Types.VARCHAR)
                .param("basePrice", player.basePrice(), Types.BIGINT)
                .param("userId", userId, Types.BIGINT)
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .param("version", expectedVersion)
                .update());
    }

    /** Auctions with a player row linked to the user, in every auction status (FEAT-021 BR-5). */
    List<Long> findAuctionIdsByUserId(long userId) {
        return FinalLog.timed("db", "player.findAuctionIdsByUser", () -> jdbc
                .sql("SELECT DISTINCT auction_id FROM player_player WHERE user_id = :userId ORDER BY auction_id")
                .param("userId", userId)
                .query(Long.class)
                .list());
    }

    /** Auction ids of unlinked player rows with this 10-digit phone (FEAT-021 BR-3). */
    List<Long> findUnlinkedAuctionIdsByPhone(String phone) {
        return FinalLog.timed("db", "player.findUnlinkedByPhone", () -> jdbc
                .sql("SELECT DISTINCT auction_id FROM player_player WHERE phone = :phone AND user_id IS NULL")
                .param("phone", phone)
                .query(Long.class)
                .list());
    }

    /**
     * Links the unlinked rows with this phone in the given auctions to the user; rows already linked are left
     * alone, so a second delivery changes nothing (FEAT-021 BR-3). The link is not visible in any response,
     * so {@code version} and {@code updated_at} stay as they are and an auctioneer's edit in flight is not
     * refused as stale.
     */
    int linkUnlinked(Collection<Long> auctionIds, String phone, long userId) {
        if (auctionIds == null || auctionIds.isEmpty()) {
            return 0;
        }
        List<Long> idList = List.copyOf(auctionIds);
        return FinalLog.timed("db", "player.linkUnlinked", () -> jdbc
                .sql("UPDATE player_player SET user_id = :userId "
                        + "WHERE auction_id IN (:auctionIds) AND phone = :phone AND user_id IS NULL")
                .param("userId", userId)
                .param("auctionIds", idList)
                .param("phone", phone)
                .update());
    }

    int updatePhotoAvailable(long auctionId, long playerId, String photoKey, String contentType, Instant now) {
        return FinalLog.timed("db", "player.updatePhoto", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET photo_key = :photoKey, photo_content_type = :contentType, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'AVAILABLE'")
                .param("photoKey", photoKey)
                .param("contentType", contentType)
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .update());
    }

    DeleteResult deleteAvailable(long auctionId, long playerId) {
        return FinalLog.timed("db", "player.delete", () -> jdbc
                .sql("DELETE FROM player_player "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'AVAILABLE' "
                        + "RETURNING photo_key")
                .param("id", playerId)
                .param("auctionId", auctionId)
                .query((rs, n) -> new DeleteResult(true, rs.getString("photo_key")))
                .optional()
                .orElse(new DeleteResult(false, null)));
    }

    List<String> deleteAllByAuction(long auctionId) {
        return FinalLog.timed("db", "player.deleteByAuction", () -> {
            List<String> keys = new ArrayList<>();
            jdbc.sql("DELETE FROM player_player WHERE auction_id = :auctionId RETURNING photo_key")
                    .param("auctionId", auctionId)
                    .query((rs, n) -> rs.getString("photo_key"))
                    .list()
                    .forEach(k -> {
                        if (k != null) {
                            keys.add(k);
                        }
                    });
            return List.copyOf(keys);
        });
    }

    Optional<PlayerRow> putUpRandom(long auctionId, Instant now) {
        return FinalLog.timed("db", "player.putUp", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'IN_BIDDING', version = version + 1, updated_at = :now "
                        + "WHERE id = (SELECT id FROM player_player "
                        + "            WHERE auction_id = :auctionId AND status = 'AVAILABLE' "
                        + "            ORDER BY random() LIMIT 1 FOR UPDATE) "
                        + "RETURNING " + SELECT_COLUMNS)
                .param("now", Timestamp.from(now))
                .param("auctionId", auctionId)
                .query(PlayerRepository::mapRow)
                .optional());
    }

    /** Guarded AVAILABLE -> IN_BIDDING for one chosen player of the auction (FEAT-024 BR-4); empty if not matched. */
    Optional<PlayerRow> putUpChosen(long auctionId, long playerId, Instant now) {
        return FinalLog.timed("db", "player.putUpChosen", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'IN_BIDDING', version = version + 1, updated_at = :now "
                        + "WHERE auction_id = :auctionId AND id = :playerId AND status = 'AVAILABLE' "
                        + "RETURNING " + SELECT_COLUMNS)
                .param("now", Timestamp.from(now))
                .param("auctionId", auctionId)
                .param("playerId", playerId)
                .query(PlayerRepository::mapRow)
                .optional());
    }

    List<Long> findAvailableBasePrices(long auctionId) {
        return FinalLog.timed("db", "player.availableBasePrices", () -> {
            List<Long> prices = jdbc
                    .sql("SELECT base_price FROM player_player WHERE auction_id = :auctionId AND status = 'AVAILABLE'")
                    .param("auctionId", auctionId)
                    .query((rs, n) -> rs.getObject("base_price", Long.class))
                    .list();
            return Collections.unmodifiableList(new ArrayList<>(prices));
        });
    }

    PlayerStatusCounts statusCounts(long auctionId) {
        return FinalLog.timed("db", "player.statusCounts", () -> jdbc
                .sql("SELECT "
                        + "count(*) FILTER (WHERE status = 'AVAILABLE') AS available, "
                        + "count(*) FILTER (WHERE status = 'IN_BIDDING') AS in_bidding, "
                        + "count(*) FILTER (WHERE status = 'SOLD') AS sold, "
                        + "count(*) FILTER (WHERE status = 'UNSOLD') AS unsold "
                        + "FROM player_player WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .query((rs, n) -> new PlayerStatusCounts(
                        rs.getInt("available"),
                        rs.getInt("in_bidding"),
                        rs.getInt("sold"),
                        rs.getInt("unsold")))
                .single());
    }

    Optional<PlayerRow> findInBidding(long auctionId) {
        return FinalLog.timed("db", "player.findInBidding", () -> jdbc
                .sql("SELECT " + SELECT_COLUMNS
                        + " FROM player_player WHERE auction_id = :auctionId AND status = 'IN_BIDDING'")
                .param("auctionId", auctionId)
                .query(PlayerRepository::mapRow)
                .optional());
    }

    int recordSale(long auctionId, long playerId, long teamId, long price, Instant soldAt, Instant now) {
        return FinalLog.timed("db", "player.recordSale", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'SOLD', sold_price = :price, sold_team_id = :teamId, "
                        + "sold_at = :soldAt, version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'IN_BIDDING'")
                .param("price", price)
                .param("teamId", teamId)
                .param("soldAt", Timestamp.from(soldAt))
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .update());
    }

    int markUnsold(long auctionId, long playerId, Instant now) {
        return FinalLog.timed("db", "player.markUnsold", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'UNSOLD', version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'IN_BIDDING'")
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .update());
    }

    int makeAvailable(long auctionId, long playerId, Instant now) {
        return FinalLog.timed("db", "player.makeAvailable", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'AVAILABLE', version = version + 1, updated_at = :now "
                        + "WHERE id = :id AND auction_id = :auctionId AND status = 'UNSOLD'")
                .param("now", Timestamp.from(now))
                .param("id", playerId)
                .param("auctionId", auctionId)
                .update());
    }

    int markAvailableUnsold(long auctionId, Instant now) {
        return FinalLog.timed("db", "player.markAvailableUnsold", () -> jdbc
                .sql("UPDATE player_player "
                        + "SET status = 'UNSOLD', version = version + 1, updated_at = :now "
                        + "WHERE auction_id = :auctionId AND status = 'AVAILABLE'")
                .param("now", Timestamp.from(now))
                .param("auctionId", auctionId)
                .update());
    }

    private static PlayerRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new PlayerRow(
                rs.getLong("id"),
                rs.getLong("auction_id"),
                rs.getString("first_name"),
                rs.getString("last_name"),
                PlayerRole.valueOf(rs.getString("role")),
                rs.getString("phone"),
                rs.getObject("base_price", Long.class),
                PlayerStatus.valueOf(rs.getString("status")),
                rs.getString("photo_key"),
                rs.getString("photo_content_type"),
                rs.getObject("sold_price", Long.class),
                rs.getObject("sold_team_id", Long.class),
                nullableInstant(rs.getTimestamp("sold_at")),
                rs.getLong("version"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getBoolean("retained"),
                nullableCaptaincy(rs.getString("captaincy")));
    }

    private static Captaincy nullableCaptaincy(String value) {
        return value == null ? null : Captaincy.valueOf(value);
    }

    private static Instant nullableInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
