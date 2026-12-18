package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.player.PlayerStatusCounts;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, PlayerRepository.class})
@ActiveProfiles("test")
class PlayerRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Autowired
    PlayerRepository repo;

    @Autowired
    JdbcClient jdbc;

    @Test
    void insertsReadsUpdatesFiltersAndDeletesInCreationOrder() {
        long auction1 = 1001L;
        long auction2 = 1002L;

        long p1 = repo.insert(auction1, new PlayerValidator.ValidPlayer(
                "Rohit", "Sharma", PlayerRole.BATSMAN, "9876543210", 2_000L), null, NOW);
        long p2 = repo.insert(auction1, new PlayerValidator.ValidPlayer(
                "Virat", null, PlayerRole.BATSMAN, null, null), null, NOW.plusSeconds(1));
        long p3 = repo.insert(auction1, new PlayerValidator.ValidPlayer(
                "Jasprit", "Bumrah", PlayerRole.BOWLER, null, 5_000L), null, NOW.plusSeconds(2));
        // Same phone in another auction is allowed
        long otherAuctionPlayer = repo.insert(auction2, new PlayerValidator.ValidPlayer(
                "Rohit", null, PlayerRole.BATSMAN, "9876543210", 1_000L), null, NOW);

        assertThat(repo.findAll(auction1, Set.of(), null))
                .extracting(PlayerRow::id)
                .containsExactly(p1, p2, p3);
        assertThat(repo.findByAuctionAndId(auction1, otherAuctionPlayer)).isEmpty();

        // Update available with optimistic lock
        assertThat(repo.updateAvailable(auction1, p1, 0L, new PlayerValidator.ValidPlayer(
                "Rohit", "S", PlayerRole.ALL_ROUNDER, null, 5_000L), null, NOW.plusSeconds(10))).isEqualTo(1);
        assertThat(repo.updateAvailable(auction1, p1, 0L, new PlayerValidator.ValidPlayer(
                "Rohit", "S", PlayerRole.ALL_ROUNDER, null, 5_000L), null, NOW.plusSeconds(11))).isEqualTo(0);

        // Photo update keeps version at 1
        assertThat(repo.updatePhotoAvailable(auction1, p1, "players/1001/1/a.jpg", "image/jpeg",
                NOW.plusSeconds(12))).isEqualTo(1);
        PlayerRow updated = repo.findByAuctionAndId(auction1, p1).orElseThrow();
        assertThat(updated.version()).isEqualTo(1L);
        assertThat(updated.photoKey()).isEqualTo("players/1001/1/a.jpg");

        // Delete available returns photo key
        PlayerRepository.DeleteResult deleted = repo.deleteAvailable(auction1, p1);
        assertThat(deleted.deleted()).isTrue();
        assertThat(deleted.photoKey()).isEqualTo("players/1001/1/a.jpg");
        assertThat(repo.findByAuctionAndId(auction1, p1)).isEmpty();

        // Delete all by auction returns remaining photo keys
        repo.updatePhotoAvailable(auction1, p2, "players/1001/2/b.png", "image/png", NOW.plusSeconds(15));
        assertThat(repo.deleteAllByAuction(auction1)).containsExactly("players/1001/2/b.png");
        assertThat(repo.countByAuction(auction1)).isZero();
        assertThat(repo.countByAuction(auction2)).isEqualTo(1);
    }

    @Test
    void enforcesUniquePhonePerAuction() {
        long auction = 2001L;
        repo.insert(auction, new PlayerValidator.ValidPlayer(
                "A", null, PlayerRole.BATSMAN, "9999900001", 2_000L), null, NOW);

        assertThatThrownBy(() -> repo.insert(auction, new PlayerValidator.ValidPlayer(
                "C", null, PlayerRole.BATSMAN, "9999900001", null), null, NOW))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void enforcesRoundBasePriceCheckConstraint() {
        long p1 = repo.insert(2002L, new PlayerValidator.ValidPlayer(
                "A", null, PlayerRole.BATSMAN, null, 2_000L), null, NOW);

        assertThatThrownBy(() -> jdbc.sql("UPDATE player_player SET base_price = 2500 WHERE id = :id")
                .param("id", p1).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesOneInBiddingPerAuction() {
        long auction = 2003L;
        long p1 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "A", null, PlayerRole.BATSMAN, null, null), null, NOW);
        long p2 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "B", null, PlayerRole.BOWLER, null, null), null, NOW);

        jdbc.sql("UPDATE player_player SET status = 'IN_BIDDING' WHERE id = :id").param("id", p1).update();
        assertThatThrownBy(() -> jdbc.sql("UPDATE player_player SET status = 'IN_BIDDING' WHERE id = :id")
                .param("id", p2).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesSoldConsistencyCheckConstraint() {
        long p1 = repo.insert(2004L, new PlayerValidator.ValidPlayer(
                "A", null, PlayerRole.BATSMAN, null, null), null, NOW);

        assertThatThrownBy(() -> jdbc.sql("UPDATE player_player SET status = 'SOLD' WHERE id = :id")
                .param("id", p1).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void providerAndLotQueriesCountFilterAndTransitionStatuses() {
        long auction = 3001L;
        long otherAuction = 3002L;
        long p1 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "P1", null, PlayerRole.BATSMAN, null, 2_000L), null, NOW);
        long p2 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "P2", null, PlayerRole.BOWLER, null, 80_000L), null, NOW);
        long p3 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "P3", null, PlayerRole.ALL_ROUNDER, null, null), null, NOW);

        assertThat(repo.basePriceViolations(auction, 5_000L, 70_000L))
                .isEqualTo(new PlayerCountProvider.BasePriceViolations(1, 1));
        assertThat(repo.findAvailableBasePrices(auction))
                .containsExactlyInAnyOrder(2_000L, 80_000L, null);

        PlayerRow lot = repo.putUpRandom(auction, NOW.plusSeconds(5)).orElseThrow();
        assertThat(lot.status()).isEqualTo(PlayerStatus.IN_BIDDING);
        assertThat(lot.version()).isEqualTo(1L);
        assertThat(repo.hasInBidding(auction)).isTrue();
        assertThat(repo.findInBidding(auction)).isPresent();

        // Mark unsold then put up another and sell it
        assertThat(repo.markUnsold(auction, lot.id(), NOW.plusSeconds(6))).isEqualTo(1);
        PlayerRow lot2 = repo.putUpRandom(auction, NOW.plusSeconds(7)).orElseThrow();
        assertThat(repo.recordSale(auction, lot2.id(), 77L, 12_000L,
                NOW.plusSeconds(8), NOW.plusSeconds(8))).isEqualTo(1);

        assertThat(repo.statusCounts(auction)).isEqualTo(new PlayerStatusCounts(1, 0, 1, 1));
        // countAvailable counts status <> 'SOLD' (AVAILABLE + UNSOLD = 2)
        assertThat(repo.countAvailable(auction)).isEqualTo(2);
        assertThat(repo.countAvailableByAuction(List.of(auction, otherAuction)))
                .containsOnly(Map.entry(auction, 2), Map.entry(otherAuction, 0));

        // Filter by soldTeamId and status combined
        assertThat(repo.findAll(auction, Set.of(), 77L)).extracting(PlayerRow::id).containsExactly(lot2.id());
        assertThat(repo.findAll(auction, Set.of(PlayerStatus.AVAILABLE), 77L)).isEmpty();
        assertThat(repo.findAll(auction, Set.of(PlayerStatus.SOLD, PlayerStatus.UNSOLD), null))
                .hasSize(2);
    }

    @Test
    void putsUpOnlyTheChosenAvailablePlayerOfTheAuction() {
        long auction = 4101L;
        long otherAuction = 4102L;
        long chosen = repo.insert(auction, player("Rohit", 2_000L), null, NOW);
        long sold = repo.insert(auction, player("Virat", 3_000L), null, NOW);
        long next = repo.insert(auction, player("Shubman", null), null, NOW);
        long spare = repo.insert(auction, player("Rishabh", null), null, NOW);
        long foreign = repo.insert(otherAuction, player("Jasprit", null), null, NOW);

        // FEAT-024 AC-4: a player of another auction is never matched
        assertThat(repo.putUpChosen(auction, foreign, NOW.plusSeconds(1))).isEmpty();
        assertThat(repo.findByAuctionAndId(otherAuction, foreign).orElseThrow().status())
                .isEqualTo(PlayerStatus.AVAILABLE);

        // AC-1: the chosen AVAILABLE player goes IN_BIDDING, version bumped, the others untouched
        PlayerRow put = repo.putUpChosen(auction, chosen, NOW.plusSeconds(2)).orElseThrow();
        assertThat(put.id()).isEqualTo(chosen);
        assertThat(put.status()).isEqualTo(PlayerStatus.IN_BIDDING);
        assertThat(put.version()).isEqualTo(1L);
        assertThat(repo.statusCounts(auction)).isEqualTo(new PlayerStatusCounts(3, 1, 0, 0));

        // BR-4 / AC-3: guarded by status = 'AVAILABLE' -> IN_BIDDING, UNSOLD and SOLD players are not matched
        assertThat(repo.putUpChosen(auction, chosen, NOW.plusSeconds(3))).isEmpty();
        assertThat(repo.markUnsold(auction, chosen, NOW.plusSeconds(4))).isEqualTo(1);
        assertThat(repo.putUpChosen(auction, chosen, NOW.plusSeconds(5))).isEmpty();
        markSold(sold, 77L, 3_000L, NOW.plusSeconds(6));
        assertThat(repo.putUpChosen(auction, sold, NOW.plusSeconds(7))).isEmpty();

        // One IN_BIDDING per auction (unique partial index): a second chosen player is refused by the database.
        // Last statement on purpose: the failed insert aborts this test's transaction.
        assertThat(repo.putUpChosen(auction, next, NOW.plusSeconds(8))).isPresent();
        assertThat(repo.statusCounts(auction)).isEqualTo(new PlayerStatusCounts(1, 1, 1, 1));
        assertThatThrownBy(() -> repo.putUpChosen(auction, spare, NOW.plusSeconds(9)))
                .isInstanceOf(DuplicateKeyException.class);
    }

    private static PlayerValidator.ValidPlayer player(String firstName, Long basePrice) {
        return new PlayerValidator.ValidPlayer(firstName, null, PlayerRole.BATSMAN, null, basePrice);
    }

    @Test
    void storesUserLinksAndReportsTheLinkedUsersAuctions() {
        long auction = 4001L;
        long otherAuction = 4002L;
        long completedAuction = 4003L;
        PlayerValidator.ValidPlayer virat = new PlayerValidator.ValidPlayer(
                "Virat", null, PlayerRole.BATSMAN, "9876540011", null);
        long p1 = repo.insert(auction, virat, 501L, NOW);
        repo.insert(otherAuction, virat, 501L, NOW);
        repo.insert(completedAuction, new PlayerValidator.ValidPlayer(
                "Rahul", null, PlayerRole.BOWLER, "9876540022", null), null, NOW);

        assertThat(userIdOf(p1)).isEqualTo(501L);
        assertThat(repo.findAuctionIdsByUserId(501L)).containsExactly(auction, otherAuction);
        assertThat(repo.findAuctionIdsByUserId(502L)).isEmpty();

        // Edit keeps, then clears the link as the service decides
        assertThat(repo.updateAvailable(auction, p1, 0L, virat, 501L, NOW.plusSeconds(1))).isEqualTo(1);
        assertThat(userIdOf(p1)).isEqualTo(501L);
        assertThat(repo.updateAvailable(auction, p1, 1L, new PlayerValidator.ValidPlayer(
                "Virat", null, PlayerRole.BATSMAN, null, null), null, NOW.plusSeconds(2))).isEqualTo(1);
        assertThat(userIdOf(p1)).isNull();
        assertThat(repo.findAuctionIdsByUserId(501L)).containsExactly(otherAuction);

        // Deleting the row removes the link
        repo.deleteAllByAuction(otherAuction);
        assertThat(repo.findAuctionIdsByUserId(501L)).isEmpty();
    }

    @Test
    void enforcesOneLinkedPlayerPerUserAndAuction() {
        long auction = 4101L;
        repo.insert(auction, new PlayerValidator.ValidPlayer(
                "A", null, PlayerRole.BATSMAN, "9876541001", null), 601L, NOW);

        assertThatThrownBy(() -> repo.insert(auction, new PlayerValidator.ValidPlayer(
                "B", null, PlayerRole.BATSMAN, "9876541002", null), 601L, NOW))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void linksOnlyUnlinkedRowsInTheGivenAuctionsAndTwiceChangesNothing() {
        String phone = "9876542001";
        long draft = 4201L;
        long completed = 4202L;
        long alreadyLinked = 4203L;
        long d = repo.insert(draft, new PlayerValidator.ValidPlayer(
                "D", null, PlayerRole.BATSMAN, phone, null), null, NOW);
        long c = repo.insert(completed, new PlayerValidator.ValidPlayer(
                "C", null, PlayerRole.BATSMAN, phone, null), null, NOW);
        long l = repo.insert(alreadyLinked, new PlayerValidator.ValidPlayer(
                "L", null, PlayerRole.BATSMAN, phone, null), 700L, NOW);

        assertThat(repo.findUnlinkedAuctionIdsByPhone(phone)).containsExactlyInAnyOrder(draft, completed);

        assertThat(repo.linkUnlinked(List.of(draft, alreadyLinked), phone, 701L)).isEqualTo(1);
        assertThat(userIdOf(d)).isEqualTo(701L);
        assertThat(userIdOf(c)).isNull();
        assertThat(userIdOf(l)).isEqualTo(700L);

        // Linking is invisible in responses: version and updated_at stay
        PlayerRow linked = repo.findByAuctionAndId(draft, d).orElseThrow();
        assertThat(linked.version()).isZero();
        assertThat(linked.updatedAt()).isEqualTo(NOW);

        assertThat(repo.linkUnlinked(List.of(draft), phone, 701L)).isZero();
        assertThat(repo.linkUnlinked(List.of(), phone, 701L)).isZero();
        assertThat(repo.findUnlinkedAuctionIdsByPhone(phone)).containsExactly(completed);
    }

    @Test
    void countStatusAvailableAndMarkAvailableUnsoldTouchOnlyAvailableRowsInThatAuction() {
        long auction = 5001L;
        long otherAuction = 5002L;
        Instant created = NOW;
        Instant priorUpdate = NOW.plusSeconds(30);
        Instant completedAt = NOW.plusSeconds(120);

        long avail1 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Avail1", null, PlayerRole.BATSMAN, null, 2_000L), null, created);
        long avail2 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Avail2", null, PlayerRole.BOWLER, null, null), null, created);
        long prevUnsold = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "PrevUnsold", null, PlayerRole.ALL_ROUNDER, null, 3_000L), null, created);
        long sold = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Sold", null, PlayerRole.WICKET_KEEPER, null, 4_000L), null, created);
        long otherAvail = repo.insert(otherAuction, new PlayerValidator.ValidPlayer(
                "OtherAvail", null, PlayerRole.BATSMAN, null, null), null, created);

        jdbc.sql("UPDATE player_player SET status = 'UNSOLD', version = 3, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(priorUpdate)).param("id", prevUnsold).update();
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = 5000, sold_team_id = 88, "
                        + "sold_at = :ts, version = 4, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(priorUpdate)).param("id", sold).update();

        // countStatusAvailable counts only AVAILABLE (2), whereas FEAT-004's countAvailable counts <> SOLD (3)
        assertThat(repo.countStatusAvailable(auction)).isEqualTo(2);
        assertThat(repo.countAvailable(auction)).isEqualTo(3);

        assertThat(repo.markAvailableUnsold(auction, completedAt)).isEqualTo(2);
        assertThat(repo.countStatusAvailable(auction)).isZero();

        PlayerRow r1 = repo.findByAuctionAndId(auction, avail1).orElseThrow();
        PlayerRow r2 = repo.findByAuctionAndId(auction, avail2).orElseThrow();
        assertThat(r1.status()).isEqualTo(PlayerStatus.UNSOLD);
        assertThat(r1.version()).isEqualTo(1L);
        assertThat(r1.updatedAt()).isEqualTo(completedAt);
        assertThat(r1.basePrice()).isEqualTo(2_000L);
        assertThat(r2.status()).isEqualTo(PlayerStatus.UNSOLD);
        assertThat(r2.version()).isEqualTo(1L);
        assertThat(r2.updatedAt()).isEqualTo(completedAt);

        // Already-UNSOLD and SOLD rows keep exact status, version, and updated_at
        PlayerRow rPrevUnsold = repo.findByAuctionAndId(auction, prevUnsold).orElseThrow();
        assertThat(rPrevUnsold.status()).isEqualTo(PlayerStatus.UNSOLD);
        assertThat(rPrevUnsold.version()).isEqualTo(3L);
        assertThat(rPrevUnsold.updatedAt()).isEqualTo(priorUpdate);

        PlayerRow rSold = repo.findByAuctionAndId(auction, sold).orElseThrow();
        assertThat(rSold.status()).isEqualTo(PlayerStatus.SOLD);
        assertThat(rSold.version()).isEqualTo(4L);
        assertThat(rSold.updatedAt()).isEqualTo(priorUpdate);

        // Other auction's AVAILABLE player is untouched
        PlayerRow rOther = repo.findByAuctionAndId(otherAuction, otherAvail).orElseThrow();
        assertThat(rOther.status()).isEqualTo(PlayerStatus.AVAILABLE);
        assertThat(rOther.version()).isZero();
        assertThat(rOther.updatedAt()).isEqualTo(created);
    }

    @Test
    void makeAvailableTransitionsOnlyUnsoldInThatAuctionAndKeepsBasePrice() {
        long auction = 6001L;
        long otherAuction = 6002L;
        Instant created = NOW;
        Instant unsoldAt = NOW.plusSeconds(10);
        Instant madeAvailableAt = NOW.plusSeconds(30);

        long unsold = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Unsold", "Player", PlayerRole.ALL_ROUNDER, "9876543210", 3_000L), null, created);
        long avail = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Avail", null, PlayerRole.BATSMAN, null, 2_000L), null, created);
        long inBidding = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Bidding", null, PlayerRole.BOWLER, null, null), null, created);
        long sold = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Sold", null, PlayerRole.WICKET_KEEPER, null, 4_000L), null, created);
        long foreignUnsold = repo.insert(otherAuction, new PlayerValidator.ValidPlayer(
                "Foreign", null, PlayerRole.BATSMAN, null, 5_000L), null, created);

        jdbc.sql("UPDATE player_player SET status = 'UNSOLD', version = 2, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(unsoldAt)).param("id", unsold).update();
        jdbc.sql("UPDATE player_player SET status = 'IN_BIDDING', version = 1, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(unsoldAt)).param("id", inBidding).update();
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = 5000, sold_team_id = 88, "
                        + "sold_at = :ts, version = 3, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(unsoldAt)).param("id", sold).update();
        jdbc.sql("UPDATE player_player SET status = 'UNSOLD', version = 1, updated_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(unsoldAt)).param("id", foreignUnsold).update();

        assertThat(repo.makeAvailable(auction, unsold, madeAvailableAt)).isEqualTo(1);
        PlayerRow restored = repo.findByAuctionAndId(auction, unsold).orElseThrow();
        assertThat(restored.status()).isEqualTo(PlayerStatus.AVAILABLE);
        assertThat(restored.version()).isEqualTo(3L);
        assertThat(restored.updatedAt()).isEqualTo(madeAvailableAt);
        assertThat(restored.basePrice()).isEqualTo(3_000L);
        assertThat(restored.phone()).isEqualTo("9876543210");

        // Second call and non-UNSOLD or foreign-auction rows update 0 rows
        assertThat(repo.makeAvailable(auction, unsold, madeAvailableAt.plusSeconds(1))).isZero();
        assertThat(repo.makeAvailable(auction, avail, madeAvailableAt)).isZero();
        assertThat(repo.makeAvailable(auction, inBidding, madeAvailableAt)).isZero();
        assertThat(repo.makeAvailable(auction, sold, madeAvailableAt)).isZero();
        assertThat(repo.makeAvailable(auction, foreignUnsold, madeAvailableAt)).isZero();

        assertThat(repo.findByAuctionAndId(otherAuction, foreignUnsold).orElseThrow().status())
                .isEqualTo(PlayerStatus.UNSOLD);
    }

    @Test
    void resultsQueriesOrderMvpByPriceDescSoldAtAscIdAscAndPlayersByIdAscWithPaging() {
        long auction = 7001L;
        long otherAuction = 7002L;

        long p1 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "TieFirstId", null, PlayerRole.BATSMAN, null, 50_000L), null, NOW);
        long p2 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "Highest", null, PlayerRole.BOWLER, null, 80_000L), null, NOW);
        long p3 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "TieSameTimeSecondId", null, PlayerRole.ALL_ROUNDER, null, 50_000L), null, NOW);
        long p4 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "TieLaterSale", null, PlayerRole.WICKET_KEEPER, null, 50_000L), null, NOW);
        long p5 = repo.insert(auction, new PlayerValidator.ValidPlayer(
                "UnsoldPlayer", null, PlayerRole.BATSMAN, null, 1_000L), null, NOW);
        long other = repo.insert(otherAuction, new PlayerValidator.ValidPlayer(
                "Other", null, PlayerRole.BATSMAN, null, 90_000L), null, NOW);

        Instant t1 = NOW.plusSeconds(10);
        Instant t2 = NOW.plusSeconds(20);
        markSold(p2, 10L, 80_000L, t2);
        markSold(p1, 10L, 50_000L, t1);
        markSold(p3, 11L, 50_000L, t1);
        markSold(p4, 11L, 50_000L, t2);
        jdbc.sql("UPDATE player_player SET status = 'UNSOLD' WHERE id = :id").param("id", p5).update();
        markSold(other, 20L, 90_000L, t1);

        assertThat(repo.countSoldByAuction(auction)).isEqualTo(4L);
        assertThat(repo.countByAuction(auction)).isEqualTo(5);

        // MVP order: p2 (80k), p1 (50k @ t1, smaller id), p3 (50k @ t1, larger id), p4 (50k @ t2); p5 excluded
        assertThat(repo.findMvpPage(auction, 2, 0)).extracting(PlayerRow::id).containsExactly(p2, p1);
        assertThat(repo.findMvpPage(auction, 2, 2)).extracting(PlayerRow::id).containsExactly(p3, p4);
        assertThat(repo.findMvpPage(auction, 2, 4)).isEmpty();

        // All players order: creation order (id ASC)
        assertThat(repo.findPlayersPage(auction, 3, 0)).extracting(PlayerRow::id).containsExactly(p1, p2, p3);
        assertThat(repo.findPlayersPage(auction, 3, 3)).extracting(PlayerRow::id).containsExactly(p4, p5);
    }

    private void markSold(long playerId, long teamId, long price, Instant soldAt) {
        jdbc.sql("UPDATE player_player SET status = 'SOLD', sold_price = :price, sold_team_id = :teamId, "
                        + "sold_at = :soldAt, version = version + 1, updated_at = :soldAt WHERE id = :id")
                .param("price", price)
                .param("teamId", teamId)
                .param("soldAt", Timestamp.from(soldAt))
                .param("id", playerId)
                .update();
    }

    private Long userIdOf(long playerId) {
        return jdbc.sql("SELECT user_id FROM player_player WHERE id = :id")
                .param("id", playerId)
                .query((rs, n) -> rs.getObject("user_id", Long.class))
                .list()
                .getFirst();
    }
}
