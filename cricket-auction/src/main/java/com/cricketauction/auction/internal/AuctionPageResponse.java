package com.cricketauction.auction.internal;

import java.util.List;

/** Paginated list response of {@code GET /api/v1/auctions}. */
record AuctionPageResponse(List<AuctionListItem> items, int page, int size, long totalElements) {
}
