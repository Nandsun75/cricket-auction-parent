package com.cricketauction.auction;

import java.util.Comparator;
import java.util.List;

/**
 * Pure bid calculation rules owned by the auction module (ADR-0021 rev5 and rev6 amendments,
 * FEAT-002 BR-10 and BR-20). Live bidding obtains this once via {@link AuctionDirectory#bidRules(long)}.
 */
public record BidRules(
        long minBid,
        long bidIncrement,
        int minPlayersPerTeam,
        int maxPlayersPerTeam,
        List<BidSlab> slabs) {

    public BidRules {
        slabs = slabs == null ? List.of() : slabs.stream()
                .sorted(Comparator.comparingLong(BidSlab::fromAmount))
                .toList();
    }

    /** Opening bid for a player: their explicit base price if set, otherwise the auction's {@code minBid}. */
    public long openingBid(Long basePrice) {
        return basePrice != null ? basePrice : minBid;
    }

    /** Raise applied on top of {@code currentPrice}: the increment of the last slab with {@code fromAmount <= currentPrice}, else {@code bidIncrement}. */
    public long currentRaise(long currentPrice) {
        long raise = bidIncrement;
        for (BidSlab slab : slabs) {
            if (slab.fromAmount() <= currentPrice) {
                raise = slab.increment();
            } else {
                break;
            }
        }
        return raise;
    }

    /** Next bid above {@code currentPrice}; thresholds never snap (E1-Q49). */
    public long nextBid(long currentPrice) {
        return Math.addExact(currentPrice, currentRaise(currentPrice));
    }

    /**
     * Three bid options {@code [N, N + r, N + 3r]} (ADR-0021 rev6, E1-Q81):
     * {@code N} is {@code openingPrice} before the first bid ({@code currentPrice == null}),
     * else {@code nextBid(currentPrice)}; {@code r = currentRaise(currentPrice != null ? currentPrice : openingPrice)}.
     */
    public List<Long> bidOptions(Long currentPrice, long openingPrice) {
        long nextValid = currentPrice == null ? openingPrice : nextBid(currentPrice);
        long raise = currentRaise(currentPrice != null ? currentPrice : openingPrice);
        return List.of(
                nextValid,
                Math.addExact(nextValid, raise),
                Math.addExact(nextValid, Math.multiplyExact(3L, raise)));
    }

    /**
     * Maximum bid a team may place on the current lot (ADR-0021 rev6 amendment (b), E1-Q85):
     * 0 when {@code squadSize >= maxPlayersPerTeam}, else {@code max(0, remaining - reserve)} where
     * {@code k = max(0, minPlayersPerTeam - squadSize - 1)} and {@code reserve} is the sum of the {@code k}
     * cheapest opening prices in {@code poolOpeningPricesAscending}, using {@code minBid} for each missing slot.
     */
    public long maxBid(long remaining, int squadSize, long[] poolOpeningPricesAscending) {
        if (squadSize >= maxPlayersPerTeam || remaining <= 0L) {
            return 0L;
        }
        int needed = Math.max(0, minPlayersPerTeam - squadSize - 1);
        long reserve = 0L;
        int poolLen = poolOpeningPricesAscending == null ? 0 : poolOpeningPricesAscending.length;
        int fromPool = Math.min(needed, poolLen);
        for (int i = 0; i < fromPool; i++) {
            reserve = Math.addExact(reserve, poolOpeningPricesAscending[i]);
        }
        int missing = needed - fromPool;
        if (missing > 0) {
            reserve = Math.addExact(reserve, Math.multiplyExact((long) missing, minBid));
        }
        return Math.max(0L, remaining - reserve);
    }
}
