package com.cricketauction.auction;

/**
 * Locks an auction row inside the caller's transaction ({@code Propagation.MANDATORY}) and enforces
 * ownership and lifecycle edit rules (ADR-0015 and rev5/rev6 amendments).
 */
public interface AuctionGuard {

    /** Locks the auction row {@code FOR SHARE} for edits, deletes, owner responses and lot actions. */
    AuctionRef lockForChange(String publicId, long actingUserId, ChangeScope scope);

    /** Locks the auction row {@code FOR UPDATE} for capped adds (team add, player add, bulk batches; D-8). */
    AuctionRef lockForAdd(String publicId, long actingUserId, ChangeScope scope);
}
