package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidSlab;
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
@Import({TestcontainersConfiguration.class, AuctionRepository.class})
@ActiveProfiles("test")
class AuctionRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Autowired
    AuctionRepository repo;

    @Autowired
    JdbcClient jdbc;

    @Test
    void insertsReadsUpdatesReplacesSlabsAndCascadeDeletes() {
        AuctionValidator.ValidAuction valid = sample("League One", NOW.plusSeconds(3600));
        long id = repo.insert(101L, "AbCdEf123456", valid, NOW);
        repo.insertSlabs(id, List.of(new BidSlab(10_000L, 1_000L), new BidSlab(50_000L, 5_000L)));

        AuctionRow loaded = repo.findByPublicId("AbCdEf123456").orElseThrow();
        assertThat(loaded.id()).isEqualTo(id);
        assertThat(loaded.status()).isEqualTo(AuctionStatus.DRAFT);
        assertThat(loaded.version()).isEqualTo(0L);
        assertThat(repo.findSlabs(id)).containsExactly(
                new BidSlab(10_000L, 1_000L),
                new BidSlab(50_000L, 5_000L));

        // Update version 0 -> 1 succeeds; stale version 0 updates 0 rows
        AuctionValidator.ValidAuction edited = sample("League Updated", NOW.plusSeconds(7200));
        assertThat(repo.updateDraft(id, 0L, edited, NOW.plusSeconds(60))).isEqualTo(1);
        assertThat(repo.updateDraft(id, 0L, edited, NOW.plusSeconds(90))).isEqualTo(0);

        repo.replaceSlabs(id, List.of(new BidSlab(20_000L, 2_000L)));
        assertThat(repo.findSlabs(id)).containsExactly(new BidSlab(20_000L, 2_000L));

        // Delete cascades slabs
        repo.deleteById(id);
        assertThat(repo.findById(id)).isEmpty();
        assertThat(repo.findSlabs(id)).isEmpty();
    }

    @Test
    void imageIsSetReplacedAndKeepsVersionAndUrlChanges() {
        long id = repo.insert(301L, "ImageAuc0001", sample("Image League", NOW.plusSeconds(3600)), NOW);
        assertThat(repo.findByPublicId("ImageAuc0001").orElseThrow().imageUrl()).isNull();
        assertThat(repo.findImage("ImageAuc0001").orElseThrow().key()).isNull();
        assertThat(repo.findImageKey(id)).isEmpty();

        assertThat(repo.updateImage(id, "auctions/1/image/first.png", "image/png", NOW.plusSeconds(1))).isEqualTo(1);
        AuctionRow first = repo.findByPublicId("ImageAuc0001").orElseThrow();
        assertThat(first.imageUrl()).isEqualTo("/api/v1/auctions/ImageAuc0001/image?v=first");
        assertThat(first.version()).isEqualTo(0L);

        repo.updateImage(id, "auctions/1/image/second.webp", "image/webp", NOW.plusSeconds(2));
        assertThat(repo.findByPublicId("ImageAuc0001").orElseThrow().imageUrl())
                .isEqualTo("/api/v1/auctions/ImageAuc0001/image?v=second");
        assertThat(repo.findImageKey(id)).contains("auctions/1/image/second.webp");
        assertThat(repo.findImage("not-a-public-id")).isEmpty();
    }

    @Test
    void listOrdersLiveThenDraftThenCompletedWithTiesByIdAndSupportsParticipationAndStatusFilters() {
        long owner = 202L;
        long otherOwner = 203L;

        long dLate = repo.insert(owner, "DraftLate001", sample("D-late", NOW.plusSeconds(300_000)), NOW);
        long dEarly = repo.insert(owner, "DraftEarl002", sample("D-early", NOW.plusSeconds(100_000)), NOW);
        long dTie1 = repo.insert(owner, "DraftTie0003", sample("D-tie-1", NOW.plusSeconds(200_000)), NOW);
        long dTie2 = repo.insert(owner, "DraftTie0004", sample("D-tie-2", NOW.plusSeconds(200_000)), NOW);
        long live = repo.insert(owner, "LiveAuct0005", sample("Live", NOW.plusSeconds(400_000)), NOW);
        long cOld = repo.insert(owner, "CompOld00006", sample("C-old", NOW.plusSeconds(50_000)), NOW);
        long cNew = repo.insert(owner, "CompNew00007", sample("C-new", NOW.plusSeconds(60_000)), NOW);
        long otherLive = repo.insert(otherOwner, "OtherLiv0008", sample("Other-Live", NOW.plusSeconds(70_000)), NOW);

        markLive(live, NOW.plusSeconds(20));
        markLive(otherLive, NOW.plusSeconds(10));
        markCompleted(cOld, NOW.minusSeconds(7200), NOW.minusSeconds(3600));
        markCompleted(cNew, NOW.minusSeconds(7200), NOW.minusSeconds(600));

        // Owner + participated in otherLive: otherLive (startedAt +10) -> live (+20) -> dEarly -> dTie1 -> dTie2 -> dLate -> cNew -> cOld
        List<AuctionRow> all = repo.findPage(owner, true, Set.of(otherLive), Set.of(), 20, 0);
        assertThat(all).extracting(AuctionRow::id)
                .containsExactly(otherLive, live, dEarly, dTie1, dTie2, dLate, cNew, cOld);
        assertThat(repo.countMatching(owner, true, Set.of(otherLive), Set.of())).isEqualTo(8L);

        // Status filter + participants-only (includeOwned = false)
        List<AuctionRow> participantOnly = repo.findPage(owner, false, Set.of(otherLive), Set.of(AuctionStatus.LIVE), 20, 0);
        assertThat(participantOnly).extracting(AuctionRow::id).containsExactly(otherLive);

        // Batch status lookup
        Map<Long, AuctionStatus> statuses = repo.findStatusesByIds(List.of(dEarly, live, cNew, 999_999L));
        assertThat(statuses).containsOnly(
                Map.entry(dEarly, AuctionStatus.DRAFT),
                Map.entry(live, AuctionStatus.LIVE),
                Map.entry(cNew, AuctionStatus.COMPLETED));
    }

    @Test
    void enforcesOneLivePerOwnerUniqueIndex() {
        long owner = 303L;
        long a1 = repo.insert(owner, "OneLive00001", sample("L1", NOW.plusSeconds(3600)), NOW);
        long a2 = repo.insert(owner, "OneLive00002", sample("L2", NOW.plusSeconds(3600)), NOW);
        markLive(a1, NOW);

        // Second LIVE auction for same owner violates partial unique index (ADR-0018)
        assertThatThrownBy(() -> markLive(a2, NOW))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void enforcesRoundMinBidCheckConstraint() {
        long a = repo.insert(304L, "RoundChk0001", sample("R1", NOW.plusSeconds(3600)), NOW);

        // Non-round min_bid violates CHECK constraint (ADR-0021)
        assertThatThrownBy(() -> jdbc.sql("UPDATE auction_auction SET min_bid = 2500 WHERE id = :id")
                .param("id", a).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void marksLiveAuctionCompletedAndRejectsNonLive() {
        long id = repo.insert(305L, "CompRepo0001", sample("Complete Repo", NOW.plusSeconds(3600)), NOW);
        assertThatThrownBy(() -> repo.markCompleted(id, NOW.plusSeconds(10)))
                .isInstanceOf(IllegalStateException.class);

        markLive(id, NOW.plusSeconds(5));
        Instant completedAt = NOW.plusSeconds(60);
        repo.markCompleted(id, completedAt);

        AuctionRow completed = repo.findById(id).orElseThrow();
        assertThat(completed.status()).isEqualTo(AuctionStatus.COMPLETED);
        assertThat(completed.completedAt()).isEqualTo(completedAt);
        assertThat(completed.updatedAt()).isEqualTo(completedAt);
        assertThat(completed.version()).isEqualTo(1L);
    }

    private void markLive(long id, Instant startedAt) {
        jdbc.sql("UPDATE auction_auction SET status = 'LIVE', started_at = :startedAt WHERE id = :id")
                .param("startedAt", Timestamp.from(startedAt))
                .param("id", id)
                .update();
    }

    private void markCompleted(long id, Instant startedAt, Instant completedAt) {
        jdbc.sql("UPDATE auction_auction SET status = 'COMPLETED', started_at = :s, completed_at = :c WHERE id = :id")
                .param("s", Timestamp.from(startedAt))
                .param("c", Timestamp.from(completedAt))
                .param("id", id)
                .update();
    }

    private static AuctionValidator.ValidAuction sample(String name, Instant start) {
        return new AuctionValidator.ValidAuction(name, start, 100_000L, 11, 15, 1_000L, 500L, List.of());
    }
}
