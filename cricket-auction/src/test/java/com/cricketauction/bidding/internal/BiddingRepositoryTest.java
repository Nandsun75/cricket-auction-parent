package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import java.time.Instant;
import java.util.List;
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
@Import({TestcontainersConfiguration.class, BiddingRepository.class})
@ActiveProfiles("test")
class BiddingRepositoryTest {

    private static final Instant OPENED = Instant.parse("2026-12-20T13:45:00Z");
    private static final Instant CLOSED = Instant.parse("2026-12-20T13:47:10Z");

    @Autowired
    BiddingRepository repo;

    @Autowired
    JdbcClient jdbc;

    @Test
    void insertsLotAndBatchBidsFindsSaleByLotIdAndCascadesOnDelete() {
        repo.insertLot(10L, 41L, "lot-abc", 1_000L, OPENED, CLOSED);
        repo.insertBids(10L, 41L, List.of(
                new LiveBidResponse(1L, 7L, 1_000L, OPENED.plusSeconds(5)),
                new LiveBidResponse(2L, 8L, 2_000L, OPENED.plusSeconds(10))));

        SaleSummary sale = repo.findSaleByLotId(10L, "lot-abc").orElseThrow();
        assertThat(sale.playerId()).isEqualTo(41L);
        assertThat(sale.teamId()).isEqualTo(8L);
        assertThat(sale.price()).isEqualTo(2_000L);
        assertThat(sale.soldAt()).isEqualTo(CLOSED);
        assertThat(sale.bidCount()).isEqualTo(2);

        // Lot lookup is scoped by auction_id
        assertThat(repo.findSaleByLotId(99L, "lot-abc")).isEmpty();

        repo.deleteByAuctionId(10L);
        assertThat(repo.findSaleByLotId(10L, "lot-abc")).isEmpty();
        Integer remainingBids = jdbc.sql("SELECT count(*) FROM bidding_bid WHERE auction_id = 10")
                .query(Integer.class)
                .single();
        assertThat(remainingBids).isZero();
    }

    @Test
    void enforcesUniqueLotId() {
        repo.insertLot(10L, 41L, "lot-unique-1", 1_000L, OPENED, CLOSED);

        assertThatThrownBy(() -> repo.insertLot(11L, 42L, "lot-unique-1", 1_000L, OPENED, CLOSED))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void enforcesUniqueSeqPerLot() {
        repo.insertLot(10L, 41L, "lot-unique-seq", 1_000L, OPENED, CLOSED);
        repo.insertBids(10L, 41L, List.of(new LiveBidResponse(1L, 7L, 1_000L, OPENED.plusSeconds(5))));

        assertThatThrownBy(() -> repo.insertBids(
                10L, 41L, List.of(new LiveBidResponse(1L, 8L, 1_500L, OPENED.plusSeconds(8)))))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void enforcesSeqAtLeastOne() {
        repo.insertLot(10L, 41L, "lot-seq-check", 1_000L, OPENED, CLOSED);

        assertThatThrownBy(() -> repo.insertBids(
                10L, 41L, List.of(new LiveBidResponse(0L, 8L, 1_500L, OPENED.plusSeconds(8)))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void findsSavedLotAndBidsInSeqOrderScopedByAuctionAndPlayer() {
        repo.insertLot(20L, 51L, "lot-card", 1_500L, OPENED, CLOSED);
        repo.insertBids(20L, 51L, List.of(
                new LiveBidResponse(2L, 8L, 2_000L, OPENED.plusSeconds(10)),
                new LiveBidResponse(1L, 7L, 1_500L, OPENED.plusSeconds(5))));
        repo.insertLot(20L, 52L, "lot-other-player", 1_000L, OPENED, CLOSED);
        repo.insertBids(20L, 52L, List.of(new LiveBidResponse(1L, 7L, 1_000L, OPENED.plusSeconds(3))));

        assertThat(repo.findLot(20L, 51L)).contains(new StoredLot(1_500L, OPENED));
        assertThat(repo.findBids(20L, 51L)).containsExactly(
                new StoredBid(1, 7L, 1_500L, OPENED.plusSeconds(5)),
                new StoredBid(2, 8L, 2_000L, OPENED.plusSeconds(10)));

        assertThat(repo.findLot(21L, 51L)).isEmpty();
        assertThat(repo.findLot(20L, 53L)).isEmpty();
        assertThat(repo.findBids(21L, 51L)).isEmpty();
        assertThat(repo.findBids(20L, 53L)).isEmpty();
    }
}
