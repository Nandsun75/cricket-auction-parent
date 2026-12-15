package com.cricketauction.auction;

import java.util.Collection;
import java.util.Map;

/**
 * Read-only public lookup API of the {@code auction} module (ADR-0017, ADR-0021, FEAT-002 BR-20).
 */
public interface AuctionDirectory {

    /** Resolves an auction by its 12-character public id, or throws 404 {@code AUCTION_NOT_FOUND}. */
    AuctionRef find(String publicId);

    /** Resolves an auction by its internal numeric id, or throws 404 {@code AUCTION_NOT_FOUND}. */
    AuctionRef findById(long auctionId);

    /** Batch-reads statuses for the given internal auction ids; missing ids are omitted from the map. */
    Map<Long, AuctionStatus> findStatusesByIds(Collection<Long> ids);

    /** Batch-reads public ids for the given internal auction ids; missing ids are omitted from the map. */
    Map<Long, String> findPublicIdsByIds(Collection<Long> ids);

    /** Loads the auction's bid rules (settings + sorted slabs), or throws 404 {@code AUCTION_NOT_FOUND}. */
    BidRules bidRules(long auctionId);
}
