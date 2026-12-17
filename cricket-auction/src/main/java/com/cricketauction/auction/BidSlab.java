package com.cricketauction.auction;

/** A bid slab overriding the default raise from {@code fromAmount} upward (ADR-0021 rev5). */
public record BidSlab(long fromAmount, long increment) {
}
