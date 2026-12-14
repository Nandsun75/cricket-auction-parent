package com.cricketauction.auction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BidRulesTest {

    // Example from EPIC-001 LLD & FEAT-002 BR-10 (E1-Q49, E1-Q53):
    // minBid=2,000, bidIncrement=5,000, slabs: 100,000 -> 10,000 and 500,000 -> 25,000
    private static final BidRules SLAB_RULES = new BidRules(
            2_000L, 5_000L, 11, 14,
            List.of(new BidSlab(500_000L, 25_000L), new BidSlab(100_000L, 10_000L))); // intentionally unsorted

    @Test
    void sortsSlabsByFromAmountAscending() {
        assertThat(SLAB_RULES.slabs()).containsExactly(
                new BidSlab(100_000L, 10_000L),
                new BidSlab(500_000L, 25_000L));
    }

    @Test
    void openingBidUsesBasePriceOrFallsBackToMinBid() {
        assertThat(SLAB_RULES.openingBid(null)).isEqualTo(2_000L);
        assertThat(SLAB_RULES.openingBid(3_000L)).isEqualTo(3_000L);
        assertThat(SLAB_RULES.openingBid(200_000L)).isEqualTo(200_000L);
    }

    @ParameterizedTest
    @CsvSource({
            "20000, 5000, 25000",
            "95000, 5000, 100000",
            "100000, 10000, 110000",
            "98000, 5000, 103000",
            "103000, 10000, 113000",
            "200000, 10000, 210000",
            "499999, 10000, 509999",
            "500000, 25000, 525000",
            "1000000, 25000, 1025000"
    })
    void currentRaiseAndNextBidFollowSlabsWithoutSnapping(long currentPrice, long expectedRaise, long expectedNext) {
        assertThat(SLAB_RULES.currentRaise(currentPrice)).isEqualTo(expectedRaise);
        assertThat(SLAB_RULES.nextBid(currentPrice)).isEqualTo(expectedNext);
    }

    @Test
    void bidOptionsBeforeFirstBidAreOpeningPlusOneAndThreeRaises() {
        // opening=2,000 -> r=5,000 -> [2,000, 7,000, 17,000]
        assertThat(SLAB_RULES.bidOptions(null, 2_000L))
                .containsExactly(2_000L, 7_000L, 17_000L);
        // opening=200,000 (in 100k slab) -> r=10,000 -> [200,000, 210,000, 230,000]
        assertThat(SLAB_RULES.bidOptions(null, 200_000L))
                .containsExactly(200_000L, 210_000L, 230_000L);
    }

    @Test
    void bidOptionsAfterBidAreCurrentPlusOneTwoAndFourRaises() {
        // current=98,000 -> r=5,000, N=103,000 -> [103,000, 108,000, 118,000]
        assertThat(SLAB_RULES.bidOptions(98_000L, 3_000L))
                .containsExactly(103_000L, 108_000L, 118_000L);
        // current=100,000 -> r=10,000, N=110,000 -> [110,000, 120,000, 140,000]
        assertThat(SLAB_RULES.bidOptions(100_000L, 2_000L))
                .containsExactly(110_000L, 120_000L, 140_000L);
    }

    @Test
    void maxBidMatchesEpic001Rev6AmendmentBExamples() {
        // E1-Q85 worked examples: minBid=1,000, min=11, max=14
        BidRules rules = new BidRules(1_000L, 500L, 11, 14, List.of());

        // squad=7, remaining=30,000, pool=[2k, 2k, 5k, 8k, 10k] -> k=3, reserve=9k -> maxBid=21,000
        assertThat(rules.maxBid(30_000L, 7, new long[]{2_000L, 2_000L, 5_000L, 8_000L, 10_000L}))
                .isEqualTo(21_000L);

        // only two players left in pool [4k, 6k] -> k=3, reserve=4k+6k+1k=11k -> maxBid=19,000
        assertThat(rules.maxBid(30_000L, 7, new long[]{4_000L, 6_000L}))
                .isEqualTo(19_000L);

        // empty pool -> k=3, reserve=3*1k=3k -> maxBid=27,000
        assertThat(rules.maxBid(30_000L, 7, new long[]{}))
                .isEqualTo(27_000L);

        // squad=10 (k=0) -> can bid full remaining
        assertThat(rules.maxBid(30_000L, 10, new long[]{2_000L, 5_000L}))
                .isEqualTo(30_000L);

        // squad=13 (< max 14, k=0) -> full remaining
        assertThat(rules.maxBid(30_000L, 13, new long[]{2_000L}))
                .isEqualTo(30_000L);

        // squad=14 (== max 14) -> 0
        assertThat(rules.maxBid(30_000L, 14, new long[]{2_000L}))
                .isEqualTo(0L);

        // remaining below reserve -> clamped to 0
        assertThat(rules.maxBid(5_000L, 7, new long[]{2_000L, 2_000L, 5_000L}))
                .isEqualTo(0L);
    }
}
