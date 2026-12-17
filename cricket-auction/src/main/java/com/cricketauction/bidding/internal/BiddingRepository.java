package com.cricketauction.bidding.internal;

import com.cricketauction.common.logging.FinalLog;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL persistence for {@code bidding_lot} and {@code bidding_bid} (FEAT-023, Spring JDBC, no JPA). */
@Repository
class BiddingRepository {

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    BiddingRepository(JdbcClient jdbc, NamedParameterJdbcTemplate namedJdbc) {
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
    }

    void insertLot(
            long auctionId,
            long playerId,
            String lotId,
            long openingPrice,
            Instant openedAt,
            Instant closedAt) {
        FinalLog.timed("db", "bidding.insertLot", () -> jdbc
                .sql("INSERT INTO bidding_lot(auction_id, player_id, lot_id, opening_price, opened_at, closed_at) "
                        + "VALUES (:auctionId, :playerId, :lotId, :openingPrice, :openedAt, :closedAt)")
                .param("auctionId", auctionId)
                .param("playerId", playerId)
                .param("lotId", lotId)
                .param("openingPrice", openingPrice)
                .param("openedAt", Timestamp.from(openedAt))
                .param("closedAt", Timestamp.from(closedAt))
                .update());
    }

    void insertBids(long auctionId, long playerId, List<LiveBidResponse> bids) {
        if (bids == null || bids.isEmpty()) {
            return;
        }
        SqlParameterSource[] batch = bids.stream()
                .map(b -> new MapSqlParameterSource()
                        .addValue("auctionId", auctionId)
                        .addValue("playerId", playerId)
                        .addValue("teamId", b.teamId())
                        .addValue("seq", Math.toIntExact(b.seq()))
                        .addValue("amount", b.amount())
                        .addValue("placedAt", Timestamp.from(b.at())))
                .toArray(SqlParameterSource[]::new);
        FinalLog.timed("db", "bidding.insertBids", () -> namedJdbc.batchUpdate(
                "INSERT INTO bidding_bid(auction_id, player_id, team_id, seq, amount, placed_at) "
                        + "VALUES (:auctionId, :playerId, :teamId, :seq, :amount, :placedAt)",
                batch));
    }

    Optional<SaleSummary> findSaleByLotId(long auctionId, String lotId) {
        return FinalLog.timed("db", "bidding.findSaleByLotId", () -> jdbc
                .sql("SELECT l.player_id, l.closed_at, w.team_id, w.amount, "
                        + "(SELECT count(*) FROM bidding_bid c "
                        + " WHERE c.auction_id = l.auction_id AND c.player_id = l.player_id) AS bid_count "
                        + "FROM bidding_lot l "
                        + "JOIN bidding_bid w ON w.auction_id = l.auction_id AND w.player_id = l.player_id "
                        + "WHERE l.auction_id = :auctionId AND l.lot_id = :lotId "
                        + "ORDER BY w.seq DESC LIMIT 1")
                .param("auctionId", auctionId)
                .param("lotId", lotId)
                .query((rs, n) -> new SaleSummary(
                        rs.getLong("player_id"),
                        rs.getLong("team_id"),
                        rs.getLong("amount"),
                        rs.getTimestamp("closed_at").toInstant(),
                        rs.getInt("bid_count")))
                .optional());
    }

    Optional<StoredLot> findLot(long auctionId, long playerId) {
        return FinalLog.timed("db", "bidding.findLot", () -> jdbc
                .sql("SELECT opening_price, opened_at FROM bidding_lot "
                        + "WHERE auction_id = :auctionId AND player_id = :playerId")
                .param("auctionId", auctionId)
                .param("playerId", playerId)
                .query((rs, n) -> new StoredLot(
                        rs.getLong("opening_price"),
                        rs.getTimestamp("opened_at").toInstant()))
                .optional());
    }

    List<StoredBid> findBids(long auctionId, long playerId) {
        return FinalLog.timed("db", "bidding.findBids", () -> jdbc
                .sql("SELECT seq, team_id, amount, placed_at FROM bidding_bid "
                        + "WHERE auction_id = :auctionId AND player_id = :playerId ORDER BY seq")
                .param("auctionId", auctionId)
                .param("playerId", playerId)
                .query((rs, n) -> new StoredBid(
                        rs.getInt("seq"),
                        rs.getLong("team_id"),
                        rs.getLong("amount"),
                        rs.getTimestamp("placed_at").toInstant()))
                .list());
    }

    void deleteByAuctionId(long auctionId) {
        FinalLog.timed("db", "bidding.deleteByAuction", () -> jdbc
                .sql("DELETE FROM bidding_lot WHERE auction_id = :auctionId")
                .param("auctionId", auctionId)
                .update());
    }
}
